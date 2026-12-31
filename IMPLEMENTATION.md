# Implementation checklist

Each gate records executed evidence. Keep unresolved checks open. See [architecture decisions](docs/architecture/decisions.md) for design rationale.

## 1. Foundation

- [x] Inspect repository, license, toolchains, local Android devices and available SDKs.
- [x] Install pinned Rust, all three Android targets, cargo-ndk, Android 37 platform, build tools and NDK.
- [x] Configure Cargo workspace, Kotlin DSL, wrapper, lockfiles, agent rules and developer commands.
- [x] Compile native libraries for all requested ABIs. Verified JNI symbol and 16 KiB ELF segment alignment on both 64-bit targets. Called protocol v1 from a host JVM.
- [x] Run setup, doctor and the developer-command tests on Linux. Confirm wrapper SHA-256 against the Gradle distribution service.
- [x] Compile and package the x86_64 debug APK from source via Gradle using compile SDK 37.2 and Kotlin 2.5.0.

## 2. Architecture proof

- [x] Exchange typed messages over JNI on a dedicated worker. Render a counter, input and native scroll surface.
- [x] Verify Android launch and Activity recreation with Espresso on Android 15 x86_64. Verify rapid edits and recovery in worker tests. Verify native error replies and worker reset on a host JVM.

## 3. Rendering engine

- [x] Specify the initial binary contract and validate shared Unicode, mount, input and frame fixtures in both languages.
- [x] Test keyed reconciliation, batched patch application, stale messages and View reuse.
- [x] Verify 10,000 rows, visible View binding, in-place moves, adapter cleanup and JNI replay rejection on Android 15. Run 300 deterministic Rust tree transitions.

## 4. Reusable foundations

- [x] Deliver semantic theme tokens, 40 native kinds, typed navigation, state transitions, platform requests and policy-controlled adapters. Run 27 Rust tests and Android unit suites.
- [x] Exercise native components, overlays, accessibility semantics, theme switching, recreation, system back and Keystore round trips on Android 15. Rerun failing editor and menu cases after corrections. Run Kotlin formatting and lint, including full connectivity and optional notifications.

## 5. Application infrastructure

- [x] Test optional HTTP with deterministic loopback fixtures, cancellation, safe retries, pagination and cache policy. Use the local JSON decoder on Android without a backend.
- [x] Verify SQLite repositories, migrations, existing-data preservation, disk-full rollback, preference persistence across new sessions and cache expiry.
- [x] Verify typed error handling, unwind recovery and Logcat integration. Run 49 host tests and examples. Compile full for all ABIs. Run lint and formatting, 20 standard app device tests plus focused minimal and full device tests. Verify scroll and editor restoration across remounts.

## 6. Template functionality

- [x] Stage and validate changes, recover partial installs, verify demo ownership and move only application namespaces. Generate Rust routes and native component compositions with tests.
- [x] Run 38 Python tests. Create a blank minimal app and a standard app with the demo in disposable Unicode paths. Generate two features and one component in each. Run Rust formatting, Clippy, app tests and clean debug app/test APK builds. Check the renamed package and label. Launch the blank build on Android 15, increment a generated counter and reopen the route at the retained value.

## 7. Demonstration application

- [x] Build Home, Components, Performance, Settings and About with offline native interactions, validated links and bundled third-party notices.
- [x] Run 66 Rust tests including English and Spanish data, 44 Python tests, nine Android journeys and remount checks, plus two full-preset tests for sample decoding and deep links. Manually verify counter, row toggle and live light/Iris palette on Android 15.

## 8. Quality assurance

- [x] Run Rust formatting, Clippy, 66 Rust tests and examples, 65 Python tests and 39 JVM tests. Run Kotlin formatting, Android lint, 31 app tests and a Keystore test on Android 15. Verify RTL gestures and text wrapping at 200% scale.
- [x] Exercise all three locked dependency graphs. Verify an incremental Gradle build with all 78 tasks up to date and configuration cache reused. Verify the 177-entry license inventory.
- [x] Verify signed and unsigned three-ABI APK and AAB packages, symbols, mapping and checksums. Use disposable signing credentials. Retain the unsigned size baseline.
- [x] Record host, JNI and emulator observations in [the performance guide](docs/performance/README.md). Exercise four Macrobenchmark journeys in AndroidX dry-run mode. Normal timing mode rejected the emulator as expected.
- [ ] Validate startup, RSS, frame budgets and battery on representative physical devices. Only emulators were available for this build.

## 9. GitHub integration

- [x] Add CI, emulator, release and dependency workflows, Dependabot and issue and pull request templates. Pin actions to full verified upstream release commits.
- [x] Check all workflows with actionlint and ShellCheck. Parse all eight YAML files, validate action references, run cargo-deny and check 177 notices with fresh caches and offline. Verify the release staging and checksum commands.
- [ ] Check GitHub-hosted workflow results after pushing. Signing and publication require explicit manual release inputs.

## 10. Final verification

- [x] Document customization, architecture, upgrades, testing, release, agent recipes and troubleshooting. Verify internal Markdown links and screenshot paths.
- [x] Capture four real Android 15 app screenshots. Verify interactive initialization, Rust examples, feature and component commands, and generated guide links. Confirm a rejected package leaves the checkout untouched.
- [x] Run all 70 Rust tests, four minimal-bridge tests and 68 Python tests from a clean archive. Verify generated metadata and script suites for all three presets. Confirm a source-only upgrade updates nine framework files and only the framework version in a renamed app's manifest.
- [x] Address demo-removal safety, disabled descendants, tab reselection, interrupted sharing, retained license pages and cache invalidation. Verify 33 app tests and a Keystore test with the full preset on Android 15.
- [x] Replace restricted Material overrides caught by clean lint with a public AndroidX accessibility action. Verify renderer lint and both Android 15 navigation tests again.
- [ ] Check the final archive, generated applications, renamed APKs, bundle, symbols and release signatures.
- [ ] Review architecture, compatibility and release evidence. List material gaps and any required external settings.
