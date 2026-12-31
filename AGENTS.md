# Rust-first Android apps

Read [architecture](ARCHITECTURE.md), nearest instructions, owning tests, local diff before major edits. Check [implementation evidence](IMPLEMENTATION.md) for unverified paths. Preserve unrelated edits. Follow scoped rules in [Rust](rust/AGENTS.md), [app](rust/app/AGENTS.md), [JNI](rust/bridge/AGENTS.md), [renderer](android/renderer/AGENTS.md), [tests](tests/AGENTS.md).

## Owners

| Source | Owns |
| --- | --- |
| `config/template.toml` | App ID, name, project, versions, initialization date, preset, overrides |
| `config/defaults.toml`, `android/settings.gradle.kts` | Profile defaults, effective modules, Gradle inputs |
| `rust/app/src/` | App state, actions, effects, features, screens, restore validation |
| `rust/state`, `rust/ui`, `rust/design-system` | Typed navigation, keyed reconciliation, semantic tokens |
| `rust/bridge`, `android/renderer` | Postcard v1, JNI, serial session, Kotlin Views, Material, RecyclerView |
| `rust/platform`, `android/platform`, `android/app` | Service contracts, Android adapters, lifecycle, host policy, packaging |
| `rust/storage`, `rust/network` | Optional Rusqlite, Tokio, Reqwest |
| `rust-toolchain.toml`, `Cargo.toml`, `android/gradle/libs.versions.toml` | Toolchain and dependency pins |
| `scripts/dev.py`, `scripts/template/` | Commands, initialization, generators, upgrades |

## Invariants

- Keep business rules, validation, navigation, declarations, data in Rust. Keep host thin. Android owns Views, IME, gestures, accessibility, animation, device APIs.
- Reuse existing components, tokens, helpers, patterns. Keep app behavior out of framework. Avoid duplicate implementations, unrelated rewrites, unjustified dependencies.
- Verify APIs and dependency compatibility before use. Document contract changes. Update both bridge ends and shared fixtures together. Keep framework namespaces stable across app renames.
- Validate external input before mutation. Bound messages, queues, retries, waits. Keep JNI, disk, network off main. Mutate Views only on main.
- Protect credentials, private data, originals, attribution. No telemetry by default. Keep permissions opt-in. Never commit keys, secrets, build outputs.
- Finish each path. Preserve errors, cancellation, cleanup, tests. Never suppress checks or remove tests for a pass.
- Edit generators and sources. Regenerate affected outputs, locks, notices. Update owning docs and [decisions](docs/architecture/decisions.md) with behavior.

## Recipes

1. **Screen** — Pick owning feature → declare `Node` children in `view.rs` with stable IDs and labels → handle typed actions → test state, Back, recreation, large text.
2. **Feature** — Run `python scripts/dev.py add-feature account_history --dry-run` → omit `--dry-run` → replace example state, actions, reducer, view, tests, generated guide → exercise Home entry. See [features](docs/development/features.md).
3. **Component** — Check [catalog](docs/components/README.md) → run `python scripts/dev.py add-component task_card` → pass state and unique IDs from caller → test reuse and accessibility. New native kind only when composition cannot fit. Update codec, renderer, disposal, fixtures.
4. **Route** — Use generated registry for simple screens. For nested flows, depend on `native-state` → define typed routes and valid roots → wire select, push, modal, Back, links → validate restored histories and parameters → test invalid paths and reselection.
5. **Persistent state** — Enable `storage` → define typed record and stable key → load via `rust/app/src/persistence.rs` on worker → save after validated changes → test missing, malformed, failed write, retry, reopen. Credentials use Keystore.
6. **Endpoint** — Enable `network` → define Serde types, `Endpoint` and auth policy → reuse `NetworkClient` on app-owned Tokio task → cancel stale work → dispatch typed completion → test loopback, timeout, offline, cancellation. Retry safe reads only. See [network](rust/network/README.md).
7. **Migration** — Retain shipped definitions in `rust/storage/src/schema.rs` → validate old schema → bump `VERSION` → migrate and set `user_version` inside transaction → test all prior versions, rollback, foreign and future databases. Never reset user data on failure.
8. **Device capability** — Check [platform contracts](docs/development/platform.md) → add typed request, result, mock, codec if missing → implement Android adapter and minimal manifest entries → allowlist in host → test denial, cancellation, stale ticket, success, teardown.
9. **Theme** — Change `App::theme` for app overrides or `rust/design-system/src/tokens.rs` for shared defaults → align launcher resources → run `cargo test --locked -p native-design` → verify [appearance and accessibility](docs/development/theming.md) on device.
10. **JNI failure** — Reproduce reducer → compare [protocol](docs/architecture/protocol.md), bytes, IDs, epochs, revisions → run `contract`, `WireTest`, `SessionTest` → check ABI, R8, redacted Logcat, Android round trip. See [debugging](docs/development/testing.md).
11. **Regression** — Pin workload, build, ABI, device → repeat [benchmarks](docs/performance/README.md) → compare matching medians and traces → isolate Rust, bridge, layout or binding cost → rerun after fix. Keep smoke results separate from physical timing.

## Gates

- Run affected tests first. Run `python scripts/dev.py check`, `python scripts/dev.py build` for integration. Use `--rust-only` on `check` for host Rust work.
- Exercise changed Android journeys on device. Check affected module combinations. Verify [release artifacts](docs/development/release.md) after packaging changes.
- Template only. Preserve `<!-- application-guide -->` in README. Review demo changes before `python scripts/template/demo_files.py --write`. Verify index without `--write`. Exercise initialization in disposable copies.
- Report commands, passes, failures, skips, environment limits. Distinguish inspection, compilation, emulator runs, physical measurements.
