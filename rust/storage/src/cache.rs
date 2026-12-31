use std::time::{Duration, SystemTime};

use rusqlite::{Connection, params};
use serde::{Serialize, de::DeserializeOwned};

use crate::{Error, Store, WriteTransaction, encode, read_value, validate_key};

pub(crate) const MAX_CACHE_ENTRY_BYTES: usize = 1024 * 1024;

/// Limits on cached keys and serialized values. Budgets apply to live rows.
#[derive(Clone, Copy, Debug)]
pub struct CacheLimits {
    pub max_entries: u16,
    pub max_entry_bytes: u32,
    pub max_bytes: u32,
    pub ttl: Duration,
}

impl Default for CacheLimits {
    fn default() -> Self {
        Self {
            max_entries: 256,
            max_entry_bytes: 256 * 1024,
            max_bytes: 8 * 1024 * 1024,
            ttl: Duration::from_secs(300),
        }
    }
}

impl CacheLimits {
    pub(crate) fn validate(self) -> Result<(), Error> {
        if self.max_entries == 0
            || !(1..=MAX_CACHE_ENTRY_BYTES as u32).contains(&self.max_entry_bytes)
            || self.max_entry_bytes > self.max_bytes
            || self.max_bytes < 2
            || !(1..=i64::MAX as u128).contains(&self.ttl.as_millis())
        {
            return Err(Error::InvalidCacheLimits);
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CachePolicy {
    FreshOnly,
    AllowExpired,
}

/// An expired value can be displayed as stale data when the network is unavailable.
#[derive(Clone, PartialEq, Eq)]
pub enum Cached<T> {
    Fresh(T),
    Expired(T),
}

impl Store {
    pub fn load_cached<T: DeserializeOwned>(
        &self,
        key: &str,
        now: SystemTime,
        policy: CachePolicy,
    ) -> Result<Option<Cached<T>>, Error> {
        load_cached(&self.connection, self.limits, key, now, policy)
    }

    pub fn save_cached<T: Serialize + ?Sized>(
        &mut self,
        key: &str,
        value: &T,
        now: SystemTime,
    ) -> Result<(), Error> {
        self.transaction(|write| write.save_cached(key, value, now))
    }

    pub fn remove_cached(&mut self, key: &str) -> Result<bool, Error> {
        self.transaction(|write| write.remove_cached(key))
    }
}

impl WriteTransaction<'_> {
    pub fn load_cached<T: DeserializeOwned>(
        &self,
        key: &str,
        now: SystemTime,
        policy: CachePolicy,
    ) -> Result<Option<Cached<T>>, Error> {
        load_cached(&self.transaction, self.limits, key, now, policy)
    }

    pub fn save_cached<T: Serialize + ?Sized>(
        &mut self,
        key: &str,
        value: &T,
        now: SystemTime,
    ) -> Result<(), Error> {
        validate_key(key)?;
        timestamp(now)?;
        let expires_at = timestamp(
            now.checked_add(self.limits.ttl)
                .ok_or(Error::InvalidTimestamp)?,
        )?;
        let available = (self.limits.max_bytes as usize)
            .checked_sub(key.len())
            .ok_or(Error::ValueTooLarge)?;
        let value = encode(value, available.min(self.limits.max_entry_bytes as usize))?;
        let savepoint = self.transaction.savepoint()?;
        savepoint.execute(
            "INSERT OR REPLACE INTO cache (key, value, expires_at) VALUES (?1, ?2, ?3)",
            params![key, value, expires_at],
        )?;
        trim(&savepoint, self.limits)?;
        savepoint.commit()?;
        Ok(())
    }

    pub fn remove_cached(&mut self, key: &str) -> Result<bool, Error> {
        validate_key(key)?;
        Ok(self
            .transaction
            .execute("DELETE FROM cache WHERE key = ?1", [key])?
            != 0)
    }
}

fn load_cached<T: DeserializeOwned>(
    connection: &Connection,
    limits: CacheLimits,
    key: &str,
    now: SystemTime,
    policy: CachePolicy,
) -> Result<Option<Cached<T>>, Error> {
    validate_key(key)?;
    let now = timestamp(now)?;
    let mut query = connection.prepare("SELECT value, expires_at FROM cache WHERE key = ?1")?;
    let mut rows = query.query([key])?;
    let Some(row) = rows.next()? else {
        return Ok(None);
    };
    let expires_at = row.get::<_, i64>(1)?;
    if expires_at <= now && policy == CachePolicy::FreshOnly {
        return Ok(None);
    }
    let value = read_value(row, limits.max_entry_bytes as usize)?;
    Ok(Some(if expires_at <= now {
        Cached::Expired(value)
    } else {
        Cached::Fresh(value)
    }))
}

fn timestamp(time: SystemTime) -> Result<i64, Error> {
    let duration = time
        .duration_since(SystemTime::UNIX_EPOCH)
        .map_err(|_| Error::InvalidTimestamp)?;
    i64::try_from(duration.as_millis()).map_err(|_| Error::InvalidTimestamp)
}

pub(crate) fn trim(connection: &Connection, limits: CacheLimits) -> Result<(), Error> {
    connection.execute(
        "DELETE FROM cache WHERE length(value) > ?1",
        [limits.max_entry_bytes],
    )?;
    connection.execute(
        "DELETE FROM cache WHERE id IN (
             SELECT id FROM (
                 SELECT id, row_number() OVER newest_first AS position,
                        sum(length(CAST(key AS BLOB)) + length(value)) OVER newest_first AS bytes
                 FROM cache
                 WINDOW newest_first AS (ORDER BY id DESC ROWS UNBOUNDED PRECEDING)
             )
             WHERE position > ?1 OR bytes > ?2
         )",
        params![limits.max_entries, limits.max_bytes],
    )?;
    Ok(())
}
