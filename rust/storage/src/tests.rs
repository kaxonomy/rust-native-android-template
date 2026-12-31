use std::{
    error::Error as StdError,
    fs,
    path::PathBuf,
    sync::atomic::{AtomicU64, Ordering},
    time::SystemTime,
};

use rusqlite::ErrorCode;
use serde::Deserialize;

use super::*;

type TestResult = Result<(), Box<dyn StdError>>;

struct TestDirectory(PathBuf);

impl TestDirectory {
    fn create() -> io::Result<Self> {
        static NEXT_ID: AtomicU64 = AtomicU64::new(0);
        for _ in 0..64 {
            let id = NEXT_ID.fetch_add(1, Ordering::Relaxed);
            let path =
                std::env::temp_dir().join(format!("native-storage-{}-{id}", std::process::id()));
            match fs::create_dir(&path) {
                Ok(()) => return Ok(Self(path)),
                Err(error) if error.kind() == io::ErrorKind::AlreadyExists => {}
                Err(error) => return Err(error),
            }
        }
        Err(io::Error::other("test directory names exhausted"))
    }

    fn database(&self) -> PathBuf {
        self.0.join("store.sqlite")
    }
}

impl Drop for TestDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn typed_preferences_persist_and_enforce_key_and_payload_limits() -> TestResult {
    #[derive(Debug, PartialEq, Deserialize, Serialize)]
    struct Preference {
        enabled: bool,
        label: String,
    }

    let dir = TestDirectory::create()?;
    let path = dir.database();
    let expected = Preference {
        enabled: true,
        label: "お知らせ".into(),
    };
    let key = "é".repeat(MAX_KEY_BYTES / 2);
    let exact_size = "p".repeat(MAX_PREFERENCE_BYTES - 2);
    {
        let mut store = Store::open(&path, CacheLimits::default())?;
        assert_eq!(store.load_preference::<Preference>(&key)?, None);
        store.save_preference(&key, &expected)?;
        store.save_preference("at-limit", &exact_size)?;
        assert!(matches!(
            store.save_preference("at-limit", &format!("{exact_size}x")),
            Err(Error::ValueTooLarge)
        ));
        for invalid in ["", "a\0b", &format!("{key}é")] {
            assert!(matches!(
                store.save_preference(invalid, &expected),
                Err(Error::InvalidKey)
            ));
        }
    }
    let mut store = Store::open(&path, CacheLimits::default())?;
    assert_eq!(store.load_preference::<Preference>(&key)?, Some(expected));
    assert_eq!(
        store.load_preference::<String>("at-limit")?,
        Some(exact_size)
    );
    assert!(matches!(
        store.load_preference::<i64>(&key),
        Err(Error::Decode(_))
    ));
    assert!(store.remove_preference(&key)?);
    assert!(!store.remove_preference(&key)?);
    Ok(())
}

#[test]
fn interrupted_transaction_keeps_preference_and_cache_evictions_invisible() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    let limits = CacheLimits {
        max_entries: 1,
        ..CacheLimits::default()
    };
    let now = SystemTime::UNIX_EPOCH + Duration::from_secs(100);
    let mut store = Store::open(&path, limits)?;
    store.transaction(|write| {
        write.save_preference("version", &1)?;
        write.save_cached("before", &11, now)
    })?;

    let reader = Store::open(&path, limits)?;
    let aborted = store.transaction(|write| {
        write.save_preference("version", &2)?;
        write.save_cached("after", &22, now)?;
        assert_eq!(write.load_preference::<i32>("version")?, Some(2));
        assert!(
            write
                .load_cached::<i32>("before", now, CachePolicy::FreshOnly)?
                .is_none()
        );
        assert_eq!(reader.load_preference::<i32>("version")?, Some(1));
        write.save_preference("", &3)
    });
    assert!(matches!(aborted, Err(Error::InvalidKey)));
    drop(store);
    drop(reader);

    let store = Store::open(&path, limits)?;
    assert_eq!(store.load_preference::<i32>("version")?, Some(1));
    assert!(matches!(
        store.load_cached::<i32>("before", now, CachePolicy::FreshOnly)?,
        Some(Cached::Fresh(11))
    ));
    assert!(
        store
            .load_cached::<i32>("after", now, CachePolicy::AllowExpired)?
            .is_none()
    );
    Ok(())
}

#[test]
fn expiration_survives_reopen_and_offline_reads_can_request_stale_data() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    let now = SystemTime::UNIX_EPOCH + Duration::from_secs(100);
    let limits = CacheLimits {
        ttl: Duration::from_secs(1),
        ..CacheLimits::default()
    };
    let mut store = Store::open(&path, limits)?;
    store.save_cached("list", &[1, 2], now)?;
    drop(store);

    let mut store = Store::open(&path, limits)?;
    let almost_expired = now + Duration::from_millis(999);
    assert!(matches!(
        store.load_cached::<[i32; 2]>("list", almost_expired, CachePolicy::FreshOnly)?,
        Some(Cached::Fresh([1, 2]))
    ));
    let expiry = now + limits.ttl;
    assert!(
        store
            .load_cached::<[i32; 2]>("list", expiry, CachePolicy::FreshOnly)?
            .is_none()
    );
    assert!(matches!(
        store.load_cached::<[i32; 2]>("list", expiry, CachePolicy::AllowExpired)?,
        Some(Cached::Expired([1, 2]))
    ));
    assert!(store.remove_cached("list")?);
    assert!(!store.remove_cached("list")?);
    Ok(())
}

#[test]
fn cache_evicts_by_write_order_and_clamps_reopened_budgets() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    let now = SystemTime::UNIX_EPOCH;
    let limits = CacheLimits {
        max_entries: 2,
        max_entry_bytes: 8,
        max_bytes: 12,
        ..CacheLimits::default()
    };
    let mut store = Store::open(&path, limits)?;
    for key in ["a", "b", "c"] {
        store.save_cached(key, &1, now)?;
    }
    assert!(
        store
            .load_cached::<i32>("a", now, CachePolicy::FreshOnly)?
            .is_none()
    );
    store.save_cached("b", "123456", now)?;
    assert!(matches!(
        store.save_cached("b", "1234567", now),
        Err(Error::ValueTooLarge)
    ));
    store.save_cached("d", "1234", now)?;
    for key in ["b", "c"] {
        assert!(
            store
                .load_cached::<String>(key, now, CachePolicy::AllowExpired)?
                .is_none()
        );
    }
    assert!(matches!(
        store.load_cached::<String>("d", now, CachePolicy::FreshOnly)?,
        Some(Cached::Fresh(value)) if value == "1234"
    ));
    drop(store);
    let reopened = Store::open(
        &path,
        CacheLimits {
            max_entry_bytes: 5,
            ..limits
        },
    )?;
    assert!(
        reopened
            .load_cached::<String>("d", now, CachePolicy::AllowExpired)?
            .is_none()
    );
    Ok(())
}

#[test]
fn failed_cache_eviction_rolls_back_its_write_even_if_the_caller_recovers() -> TestResult {
    let limits = CacheLimits {
        max_entries: 1,
        ..CacheLimits::default()
    };
    let now = SystemTime::UNIX_EPOCH;
    let mut store = Store::open(":memory:", limits)?;
    store.save_cached("before", &1, now)?;
    store.connection.execute_batch(
        "CREATE TEMP TRIGGER block_eviction BEFORE DELETE ON cache
         WHEN OLD.key = 'before'
         BEGIN SELECT RAISE(ABORT, 'synthetic private text'); END;",
    )?;
    store.transaction(|write| {
        let result = write.save_cached("after", &2, now);
        assert!(matches!(&result, Err(Error::Database(_))));
        assert!(!format!("{result:?}").contains("synthetic private text"));
        write.save_preference("unrelated", &true)
    })?;
    assert!(matches!(
        store.load_cached::<i32>("before", now, CachePolicy::FreshOnly)?,
        Some(Cached::Fresh(1))
    ));
    assert!(
        store
            .load_cached::<i32>("after", now, CachePolicy::FreshOnly)?
            .is_none()
    );
    assert_eq!(store.load_preference::<bool>("unrelated")?, Some(true));
    Ok(())
}

// Frozen fixture for the first released schema, independent of the migration functions.
fn v1_database(path: &Path) -> rusqlite::Result<Connection> {
    let connection = Connection::open(path)?;
    connection.execute_batch(
        "CREATE TABLE preferences (
             key TEXT PRIMARY KEY NOT NULL CHECK(length(CAST(key AS BLOB)) BETWEEN 1 AND 128),
             value BLOB NOT NULL CHECK(length(value) BETWEEN 1 AND 65536)
         ) STRICT;
         PRAGMA application_id = 0x524E4154;
         PRAGMA user_version = 1;",
    )?;
    connection.execute(
        "INSERT INTO preferences VALUES ('legacy-item', ?1)",
        [b"\"old value\"".as_slice()],
    )?;
    Ok(connection)
}

#[test]
fn upgrades_nonempty_v1_and_reopens_v2() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    drop(v1_database(&path)?);
    let mut store = Store::open(&path, CacheLimits::default())?;
    assert_eq!(
        store.load_preference::<String>("legacy-item")?.as_deref(),
        Some("old value")
    );
    store.save_cached("new-table", &3, SystemTime::UNIX_EPOCH)?;
    drop(store);
    let store = Store::open(&path, CacheLimits::default())?;
    assert_eq!(
        store
            .connection
            .pragma_query_value(None, "user_version", |row| row.get::<_, i64>(0))?,
        2
    );
    assert!(matches!(
        store.load_cached::<i32>("new-table", SystemTime::UNIX_EPOCH, CachePolicy::FreshOnly)?,
        Some(Cached::Fresh(3))
    ));
    Ok(())
}

#[test]
fn rolls_back_version_and_rows_when_migration_runs_out_of_pages() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    let mut connection = v1_database(&path)?;
    let pages = connection.pragma_query_value(None, "page_count", |row| row.get::<_, i64>(0))?;
    // One free page allows the new table allocation, then creating its index fails.
    connection.pragma_update(None, "max_page_count", pages + 1)?;
    assert!(matches!(
        schema::migrate(&mut connection, CacheLimits::default()),
        Err(Error::Database(error)) if error.sqlite_error_code() == Some(ErrorCode::DiskFull)
    ));
    drop(connection);

    let connection = Connection::open(&path)?;
    assert_eq!(
        connection.pragma_query_value(None, "user_version", |row| row.get::<_, i64>(0))?,
        1
    );
    assert_eq!(
        connection.query_row(
            "SELECT count(*) FROM sqlite_schema WHERE name = 'cache'",
            [],
            |row| row.get::<_, i64>(0)
        )?,
        0
    );
    assert_eq!(
        load_preference::<String>(&connection, "legacy-item")?.as_deref(),
        Some("old value")
    );
    drop(connection);
    let store = Store::open(&path, CacheLimits::default())?;
    assert_eq!(
        store.load_preference::<String>("legacy-item")?.as_deref(),
        Some("old value")
    );
    Ok(())
}

#[test]
fn rejects_foreign_and_future_databases_without_mutating_them() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    let connection = Connection::open(&path)?;
    connection.execute_batch(
        "CREATE TABLE unrelated (content INTEGER); INSERT INTO unrelated VALUES (1);",
    )?;
    drop(connection);
    let before = fs::read(&path)?;
    assert!(matches!(
        Store::open(&path, CacheLimits::default()),
        Err(Error::WrongDatabase)
    ));
    assert_eq!(fs::read(&path)?, before);

    let future = dir.0.join("future.sqlite");
    let connection = v1_database(&future)?;
    connection.pragma_update(None, "user_version", 999)?;
    drop(connection);
    let before = fs::read(&future)?;
    assert!(matches!(
        Store::open(&future, CacheLimits::default()),
        Err(Error::FutureSchema(999))
    ));
    assert_eq!(fs::read(&future)?, before);
    Ok(())
}

#[test]
fn rejects_changed_schema_and_corrupt_files_and_reports_decode_errors() -> TestResult {
    let dir = TestDirectory::create()?;
    let path = dir.database();
    let connection = v1_database(&path)?;
    connection.execute_batch("ALTER TABLE preferences ADD COLUMN extra TEXT")?;
    drop(connection);
    assert!(matches!(
        Store::open(&path, CacheLimits::default()),
        Err(Error::InvalidSchema)
    ));

    let corrupt = dir.0.join("corrupt.sqlite");
    let bytes = b"synthetic non-SQLite file";
    fs::write(&corrupt, bytes)?;
    assert!(matches!(
        Store::open(&corrupt, CacheLimits::default()),
        Err(Error::Database(_))
    ));
    assert_eq!(fs::read(&corrupt)?, bytes);

    let bad_value = dir.0.join("invalid-value.sqlite");
    let connection = v1_database(&bad_value)?;
    connection.execute("UPDATE preferences SET value = ?1", [b"1 2".as_slice()])?;
    drop(connection);
    let store = Store::open(&bad_value, CacheLimits::default())?;
    assert!(matches!(
        store.load_preference::<i32>("legacy-item"),
        Err(Error::Decode(_))
    ));
    Ok(())
}
