# Native storage

`native-storage` is an optional Rust crate for typed preferences and cached offline data. It uses bundled SQLite and has no Android dependencies. Open the database in the application's private directory and use it on the serial worker. The caller owns the database path, worker lifetime, and storage feature selection. Keep credentials and sensitive data in the platform secure storage service.

```rust
use std::{path::Path, time::SystemTime};

use native_storage::{CacheLimits, CachePolicy, Cached, Error, Store};

fn local_items(path: &Path, offline: bool) -> Result<Option<Cached<Vec<u32>>>, Error> {
    let mut store = Store::open(path, CacheLimits::default())?;
    let now = SystemTime::now();
    let policy = if offline {
        CachePolicy::AllowExpired
    } else {
        CachePolicy::FreshOnly
    };
    store.transaction(|write| {
        let visits = write.load_preference::<u32>("visits")?.unwrap_or_default();
        write.save_preference("visits", &visits.saturating_add(1))?;
        write.load_cached("items", now, policy)
    })
}
```

Preferences and cache values use Serde's JSON data model. Assign a stable key and type to each value. Evolve stored structs with Serde defaults or migrate changed representations explicitly. Keys accept 1 to 128 UTF-8 bytes. Each encoded preference can hold up to 64 KiB. A missing key returns `Ok(None)`. Invalid values and failed database operations return typed errors. The outer error message and debug format omit raw SQLite and serialization details. Treat error sources as potentially sensitive.

`save_cached` records an expiry using the supplied clock and the configured TTL at millisecond resolution. `FreshOnly` returns a miss at the expiry time. `AllowExpired` can read retained stale data as `Cached::Expired`. The caller chooses when stale data is suitable, such as when a refresh is unavailable. On write and open, the store limits the number of live cache rows, bytes per encoded value, and total encoded value and key bytes. When space runs out, the least recently written rows are evicted. SQLite can reuse pages after deletion, so the logical cache budget can differ from the on-disk file size.

The crate owns the database schema. It identifies databases by application ID, checks the declared schema and SQLite integrity, and applies all pending migrations in one transaction. Version 1 creates preferences. Version 2 adds the cache. Keep shipped definitions stable and add a new migration for schema changes. Foreign, incompatible, and corrupt databases return errors and remain available for diagnosis.

Use `Store::transaction` for coordinated reads and writes across the repositories. Successful callbacks commit their changes. A callback error rolls back the whole transaction, including cache evictions. SQLite waits up to 500 ms for a database lock. Callbacks should keep work brief and handle only local database operations.
