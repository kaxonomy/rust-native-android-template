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
- [x] Enable the GitHub template setting and check the first hosted push. CI passed all three generated app builds, the three-ABI debug build and the host suite. Dependency checks, unsigned release verification and macOS tests passed. Signing and publication require explicit manual release inputs.
- [x] Write LF fixtures on every host and test CRLF preview and generation. The first cross-platform pass ran 69 Python tests on Linux and macOS. Windows passed 66 and skipped three cases requiring symlink privileges or an unsupported filename.
- [x] Resolve SDK tools missing from PATH and share one isolated `ANDROID_AVD_HOME` across setup and launch. Verify device discovery and early-exit reporting. Pass [hosted Android 15 instrumentation and optimized-app smoke tests](https://github.com/kaxonomy/rust-native-android-template/actions/runs/52913666252) on the full debug and standard benchmark builds.
- [x] Reproduce a missing AndroidX POM after partial Gradle cache restoration. Omit all 68 runtime module POMs and two required parent POMs in a disposable cache, resolve them through Gradle, compare their bytes with a clean cache and verify all 177 notices online and offline. Pass 72 Python tests on Linux. See [GitHub Actions](https://github.com/kaxonomy/rust-native-android-template/actions) for current results.

## 10. Final verification

- [x] Document customization, architecture, upgrades, testing, release, agent recipes and troubleshooting. Verify internal Markdown links and screenshot paths.
- [x] Capture four real Android 15 app screenshots. Verify interactive initialization, Rust examples, feature and component commands, and generated guide links. Confirm a rejected package leaves the checkout untouched.
- [x] Run all 70 Rust tests, four minimal-bridge tests and 68 Python tests from a clean archive. Verify generated metadata and script suites for all three presets. Confirm a source-only upgrade updates nine framework files and only the framework version in a renamed app's manifest.
- [x] Address demo-removal safety, disabled descendants, tab reselection, interrupted sharing, retained license pages and cache invalidation. Verify 33 app tests and a Keystore test with the full preset on Android 15.
- [x] Replace restricted Material overrides caught by clean lint with a public AndroidX accessibility action. Verify both Android 15 navigation tests and manually tap the selected Settings tab from Licenses to return to its root. Complete independent review with all seven findings resolved.
- [x] Build a clean Git archive with the Gradle build cache disabled. Run Kotlin formatting, Android lint (zero errors, 15 warnings), 39 JVM tests and 68 Python tests. Verify the three-ABI debug APK, instrumentation APK and benchmark test APK. Check that all 242 source files still match the archive.
- [x] Initialize three clean applications in paths with spaces and Unicode. Keep the demo on standard and remove it on minimal and full. Generate features and a component, compile all three app and test packages, and verify packaged labels, IDs, permissions and ABI. Check all nine preset and Rust target pairs. Confirm dry runs, rejected reinitialization, Git history and attribution preservation.
- [x] Verify optimized signed and unsigned APKs and App Bundles, matching APK and bundle certificates, R8 map, native symbols and all seven checksums per distribution. Use a temporary test key only. The unsigned standard APK measured 8,576,474 bytes for three ABIs, within 10% of the reference.
- [x] Run 33 standard app tests and one Keystore test each on Android 8 (API 26) and Android 17 (API 37, 16 KiB pages). Exercise the signed release on both. On Android 17, search and update a row, then verify the About route and counter survive background process death and reopening from Recents.
- [x] Check the generated minimal app on Android 8. Verify a generated feature retains state on return. Isolate an Espresso conflict with another UI automation client. Wait for the snackbar slide-in before tapping its action. Rebuild all three generated test APKs, pass the revised 25-test suite on Android 8 and verify the action on Android 17.
- [x] Run 25 tests on a generated full app without the demo on Android 17. Clone the published template, follow the README's blank standard app example, generate a feature and component, pass 56 Rust tests, build the APK and increment the generated counter on Android 17.

Physical-device budgets remain open. The emulator runs cover x86_64. ARM libraries were compiled and inspected. Actual TalkBack speech, vendor-specific services, store delivery and production signing were outside these runs.
