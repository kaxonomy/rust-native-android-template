# Application features

- Start in `src/features/<name>/`. Read `src/features/mod.rs` for registration, `src/lib.rs` for dispatch. Keep changes local to owning feature.
- Generate new features via `python scripts/dev.py add-feature NAME` from repository root. Preserve registry marker, order, base IDs. Reserve base for Home. Use offsets 1–999 per feature.
- Keep state, event translation, reducer, view, tests together. Return change flag after mutations. Derive UI from state. Check current route and action eligibility within batches.
- Keep `State` bounded. Skip secrets, service handles, caches, transient pending flags. Bump `SNAPSHOT_VERSION` for incompatible layouts. Validate restored values and routes.
- Keep durable writes separate from snapshots. Handle failure and retry. Never overwrite unreadable records. Cancel expired tasks. Ignore late completions.
- Test `cargo test --locked --manifest-path rust/app/Cargo.toml --all-features` and affected reduced profiles. Exercise entry, interaction, Back, restoration.
