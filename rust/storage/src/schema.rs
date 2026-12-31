use rusqlite::{Connection, TransactionBehavior, params};

use crate::{CacheLimits, Error, MAX_KEY_BYTES, MAX_PREFERENCE_BYTES, cache};

const APPLICATION_ID: i32 = 0x524E_4154;
const VERSION: i64 = 2;

fn preferences_table() -> String {
    format!(
        "CREATE TABLE preferences (
             key TEXT PRIMARY KEY NOT NULL CHECK(length(CAST(key AS BLOB)) BETWEEN 1 AND {MAX_KEY_BYTES}),
             value BLOB NOT NULL CHECK(length(value) BETWEEN 1 AND {MAX_PREFERENCE_BYTES})
         ) STRICT"
    )
}

fn cache_table() -> String {
    let max = cache::MAX_CACHE_ENTRY_BYTES;
    format!(
        "CREATE TABLE cache (
             id INTEGER PRIMARY KEY,
             key TEXT UNIQUE NOT NULL CHECK(length(CAST(key AS BLOB)) BETWEEN 1 AND {MAX_KEY_BYTES}),
             value BLOB NOT NULL CHECK(length(value) BETWEEN 1 AND {max}),
             expires_at INTEGER NOT NULL CHECK(expires_at >= 0)
         ) STRICT"
    )
}

pub(super) fn migrate(connection: &mut Connection, limits: CacheLimits) -> Result<(), Error> {
    let transaction = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let application_id =
        transaction.pragma_query_value(None, "application_id", |row| row.get::<_, i32>(0))?;
    let version =
        transaction.pragma_query_value(None, "user_version", |row| row.get::<_, i64>(0))?;
    let preferences = preferences_table();
    let cache = cache_table();
    let schema = [
        ("preferences", preferences.as_str()),
        ("cache", cache.as_str()),
    ];

    match (application_id, version) {
        (0, 0) if schema_matches(&transaction, &[])? => {}
        (APPLICATION_ID, 1 | 2) => {
            let expected = if version == 1 {
                &schema[..1]
            } else {
                &schema[..]
            };
            if !schema_matches(&transaction, expected)? {
                return Err(Error::InvalidSchema);
            }
            let valid = transaction.query_row(
                "SELECT quick_check = 'ok' FROM pragma_quick_check(1)",
                [],
                |row| row.get::<_, bool>(0),
            )?;
            if !valid {
                return Err(Error::Integrity);
            }
        }
        (APPLICATION_ID, version) if version > VERSION => return Err(Error::FutureSchema(version)),
        (APPLICATION_ID, _) => return Err(Error::InvalidSchema),
        _ => return Err(Error::WrongDatabase),
    }

    if version == 0 {
        transaction.execute(&preferences, [])?;
        transaction.pragma_update(None, "application_id", APPLICATION_ID)?;
        transaction.pragma_update(None, "user_version", 1)?;
    }
    if version < 2 {
        transaction.execute(&cache, [])?;
        transaction.pragma_update(None, "user_version", 2)?;
    }
    cache::trim(&transaction, limits)?;
    transaction.commit()?;
    Ok(())
}

// This crate owns the database schema, including indexes and triggers.
fn schema_matches(connection: &Connection, tables: &[(&str, &str)]) -> Result<bool, Error> {
    let objects = connection.query_row(
        "SELECT count(*) FROM sqlite_schema WHERE name NOT GLOB 'sqlite_*'",
        [],
        |row| row.get::<_, i64>(0),
    )?;
    if objects != tables.len() as i64 {
        return Ok(false);
    }
    for (name, sql) in tables {
        let matches = connection.query_row(
            "SELECT EXISTS (
                 SELECT 1 FROM sqlite_schema WHERE name = ?1 AND type = 'table' AND sql = ?2
             )",
            params![name, sql],
            |row| row.get::<_, bool>(0),
        )?;
        if !matches {
            return Ok(false);
        }
    }
    Ok(true)
}
