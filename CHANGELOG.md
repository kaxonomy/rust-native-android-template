# Changelog

Versions here describe the template and framework. Application versions in [config/template.toml](config/template.toml) advance independently. See [maintenance](docs/development/maintenance.md) and [upgrades](docs/development/upgrading.md).

## 0.1.0 · Initial source baseline

- Rust-owned application state, typed navigation, native UI declarations, keyed updates and an Android View renderer with Material controls and virtualized lists.
- A versioned Postcard JNI bridge, worker-thread dispatch, Activity reattachment, task snapshots and typed device services.
- Minimal, standard and full profiles. Optional SQLite, HTTP, connectivity, image loading, links and notification support.
- An offline, removable five-screen demo, a blank starter, safe initialization, feature and component generators, and a local framework upgrade preview.
- Locked Android and Cargo builds, host and device tests, performance comparison tools, release verification and optional signing and publishing.

### Compatibility

Android API 26 or newer on arm64-v8a, armeabi-v7a or x86_64. Build with the pinned [Rust toolchain](rust-toolchain.toml), [Android versions](android/gradle/libs.versions.toml) and committed wrapper. This baseline uses [protocol v1](docs/architecture/protocol.md), app snapshot v3 and SQLite schema v2. Version 1 databases gain the cache table transactionally. An incompatible transient snapshot starts a new task. Future or unrecognized databases are refused without a reset.

For a new app, follow [initialization](docs/development/initialization.md). This is the first template baseline. No earlier template release or GitHub release tag is required.
