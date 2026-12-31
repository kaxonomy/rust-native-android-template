//! Synchronous SQLite repositories for ordinary preferences and offline cache data.
#![forbid(unsafe_code)]

mod cache;
mod schema;
#[cfg(test)]
mod tests;

use std::{fmt, io, path::Path, time::Duration};

use rusqlite::{Connection, OpenFlags, Transaction, TransactionBehavior, params};
use serde::{Serialize, de::DeserializeOwned};

pub use cache::{CacheLimits, CachePolicy, Cached};

const MAX_KEY_BYTES: usize = 128;
const MAX_PREFERENCE_BYTES: usize = 64 * 1024;

#[derive(thiserror::Error)]
pub enum Error {
    #[error("SQLite storage operation failed")]
    Database(#[from] rusqlite::Error),
    #[error("database belongs to a different application")]
    WrongDatabase,
    #[error("unsupported future storage schema version {0}")]
    FutureSchema(i64),
    #[error("database schema does not match its declared version")]
    InvalidSchema,
    #[error("database integrity check failed")]
    Integrity,
    #[error("storage key must be 1 to 128 UTF-8 bytes without NUL")]
    InvalidKey,
    #[error("invalid cache limits")]
    InvalidCacheLimits,
    #[error("cache timestamp is outside the supported range")]
    InvalidTimestamp,
    #[error("serialized value exceeds its storage limit")]
    ValueTooLarge,
    #[error("stored value could not be encoded")]
    Encode(#[source] serde_json::Error),
    #[error("stored value could not be decoded")]
    Decode(#[source] serde_json::Error),
}

// SQLite and application serializers can include user data in their error messages.
impl fmt::Debug for Error {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        fmt::Display::fmt(self, formatter)
    }
}

/// Owns one connection. Open and use the store on a worker thread.
pub struct Store {
    connection: Connection,
    limits: CacheLimits,
}

impl Store {
    /// Open or initialize an application-private database. The parent directory must exist.
    pub fn open(path: impl AsRef<Path>, limits: CacheLimits) -> Result<Self, Error> {
        limits.validate()?;
        let flags = OpenFlags::SQLITE_OPEN_READ_WRITE
            | OpenFlags::SQLITE_OPEN_CREATE
            | OpenFlags::SQLITE_OPEN_NO_MUTEX;
        let mut connection = Connection::open_with_flags(path, flags)?;
        connection.busy_timeout(Duration::from_millis(500))?;
        connection.pragma_update(None, "trusted_schema", false)?;
        connection.pragma_update(None, "synchronous", "FULL")?;
        schema::migrate(&mut connection, limits)?;
        Ok(Self { connection, limits })
    }

    pub fn load_preference<T: DeserializeOwned>(&self, key: &str) -> Result<Option<T>, Error> {
        load_preference(&self.connection, key)
    }

    pub fn save_preference<T: Serialize + ?Sized>(
        &mut self,
        key: &str,
        value: &T,
    ) -> Result<(), Error> {
        self.transaction(|write| write.save_preference(key, value))
    }

    pub fn remove_preference(&mut self, key: &str) -> Result<bool, Error> {
        self.transaction(|write| write.remove_preference(key))
    }

    /// Commit the supplied operations together. An error or unwinding callback rolls back.
    pub fn transaction<T>(
        &mut self,
        operation: impl FnOnce(&mut WriteTransaction<'_>) -> Result<T, Error>,
    ) -> Result<T, Error> {
        let transaction = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let mut write = WriteTransaction {
            transaction,
            limits: self.limits,
        };
        let result = operation(&mut write)?;
        write.transaction.commit()?;
        Ok(result)
    }
}

/// Reads and writes within a single application transaction.
pub struct WriteTransaction<'a> {
    transaction: Transaction<'a>,
    limits: CacheLimits,
}

impl WriteTransaction<'_> {
    pub fn load_preference<T: DeserializeOwned>(&self, key: &str) -> Result<Option<T>, Error> {
        load_preference(&self.transaction, key)
    }

    pub fn save_preference<T: Serialize + ?Sized>(
        &mut self,
        key: &str,
        value: &T,
    ) -> Result<(), Error> {
        validate_key(key)?;
        let value = encode(value, MAX_PREFERENCE_BYTES)?;
        self.transaction.execute(
            "INSERT INTO preferences (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn remove_preference(&mut self, key: &str) -> Result<bool, Error> {
        validate_key(key)?;
        Ok(self
            .transaction
            .execute("DELETE FROM preferences WHERE key = ?1", [key])?
            != 0)
    }
}

fn load_preference<T: DeserializeOwned>(
    connection: &Connection,
    key: &str,
) -> Result<Option<T>, Error> {
    validate_key(key)?;
    let mut query = connection.prepare("SELECT value FROM preferences WHERE key = ?1")?;
    let mut rows = query.query([key])?;
    rows.next()?
        .map(|row| read_value(row, MAX_PREFERENCE_BYTES))
        .transpose()
}

fn validate_key(key: &str) -> Result<(), Error> {
    if key.is_empty() || key.len() > MAX_KEY_BYTES || key.contains('\0') {
        return Err(Error::InvalidKey);
    }
    Ok(())
}

fn encode<T: Serialize + ?Sized>(value: &T, limit: usize) -> Result<Vec<u8>, Error> {
    struct BoundedWriter {
        bytes: Vec<u8>,
        limit: usize,
        overflowed: bool,
    }

    impl io::Write for BoundedWriter {
        fn write(&mut self, input: &[u8]) -> io::Result<usize> {
            if input.len() > self.limit - self.bytes.len() {
                self.overflowed = true;
                return Err(io::Error::other("storage value is too large"));
            }
            self.bytes.extend_from_slice(input);
            Ok(input.len())
        }

        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    let mut writer = BoundedWriter {
        bytes: Vec::new(),
        limit,
        overflowed: false,
    };
    let result = serde_json::to_writer(&mut writer, value);
    if writer.overflowed {
        return Err(Error::ValueTooLarge);
    }
    result.map_err(Error::Encode)?;
    Ok(writer.bytes)
}

fn read_value<T: DeserializeOwned>(row: &rusqlite::Row<'_>, limit: usize) -> Result<T, Error> {
    let bytes = row.get_ref(0)?.as_blob().map_err(|_| Error::Integrity)?;
    if bytes.len() > limit {
        return Err(Error::ValueTooLarge);
    }
    serde_json::from_slice(bytes).map_err(Error::Decode)
}
