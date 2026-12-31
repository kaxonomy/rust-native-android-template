# Testing and debugging

Run commands from the repository root after [setup](environment.md). Examples use `python`. Use `python3` or `py -3` if necessary. In Windows shells replace `android/gradlew` with `android\gradlew.bat`. Start with the smallest test that reproduces the change.

## Local checks

```console
python scripts/dev.py check
python scripts/dev.py build
python scripts/test/check_apk.py android/app/build/outputs/apk/debug/app-debug.apk --abis arm64-v8a,armeabi-v7a,x86_64
```

`check` runs Rust formatting, Clippy, workspace tests with all features, Python tests, Kotlin formatting checks, Android lint and local JVM tests. Use `format` to apply Rust and Kotlin formatting. Build separately to verify cargo-ndk, native packaging and the manifest. The APK check inspects the configured application ID, versions, SDK, Android platform permission set, ABIs and native library metadata. Use `--preset` and `--abis` consistently when testing a specific build.

| Change | Focused checks |
| --- | --- |
| Reducer or view declaration | `cargo test --locked --manifest-path rust/app/Cargo.toml --all-features` |
| Navigation or reconciliation | `cargo test --locked -p native-state -p native-ui` |
| Optional storage or network | `cargo test --locked -p native-storage -p native-network` with synthetic databases and loopback HTTP |
| Minimal bridge | `cargo test --locked -p native-bridge --no-default-features --features minimal` |
| Shared wire fixtures | `cargo test --locked -p native-bridge --test contract` and `android/gradlew -p android :renderer:testDebugUnitTest --tests '*WireTest'` |
| Worker ordering and lifecycle | `android/gradlew -p android :renderer:testDebugUnitTest --tests '*SessionTest'` |
| Template, CLI, upgrades or packaging | `python -m unittest discover -s tests -v` |
| Host without an SDK | `python scripts/dev.py check --rust-only` |

Test changed presets explicitly. A workspace test builds all members and cannot establish which dependencies ship. When maintaining the template, verify the demo index with `python scripts/template/demo_files.py`. For initialization changes, use separate disposable copies. [CI](../../.github/workflows/ci.yml) exercises non-ASCII names, preview, renaming, both demo choices, generators and compilation. Fresh-template suites skip in initialized apps. A blank app also omits demo journeys and list benchmarks.

## Real Android integration

Use an isolated, authorized emulator or test phone with no personal accounts. Match the ABI to the device. Gradle connected tests can act on multiple connected devices. Disconnect unrelated targets first. The commands below assume one x86_64 emulator.

End any UI inspection session you started before running instrumentation. If Logcat reports `UiAutomationService … already registered!`, another client can interfere with Espresso's failure reporting and shutdown. Preserve the first failure and rerun with the test runner alone.

```console
android/gradlew -p android :app:connectedDebugAndroidTest :platform:connectedDebugAndroidTest -Pabis=x86_64 -Ppreset=full
python scripts/dev.py benchmark --android --smoke --abis x86_64
```

The first command installs test packages, executes real JNI and exercises platform and UI behavior. Repeat for the shipped preset when different. Read the reports under `android/<module>/build/reports/androidTests/connected/` and the corresponding test results. Verify skipped tests and the reason. The second command exercises optimized AndroidX journeys in dry-run mode. Use a physical phone for [performance conclusions](../performance/README.md).

For UI changes, cover keyboard editing and composition, focus order, TalkBack labels, larger text, RTL, system contrast and reduced motion. Test rotation, background and return, rapid actions, system Back and cancellation of a gesture or external prompt. Confirm durable changes after a new launch. Activity recreation keeps the ViewModel alive. To check process restoration separately, background a disposable task, have Android stop its background process and reopen the existing task from Recents. A force-stop or removing the task changes that experiment. Preserve private data by using synthetic records. Check both recovery and refusal of invalid state.

## Isolate a bridge failure

1. Reproduce the action as a Rust reducer test. Inspect IDs, event types, disabled ancestors, current route, snapshot version and `App::update`'s change flag.
2. Check the [binary contract](../architecture/protocol.md) in both languages. Test a valid request and reply, truncation, malformed lengths, replay, stale epochs and boundary sizes. Keep the shared bytes under [tests/fixtures](../../tests/fixtures) intentional.
3. Check the serial worker and main-thread acknowledgment with `SessionTest`. Observe the `NativeSession` and `NativeRuntime` Logcat tags and filter by the app process. Protocol codes distinguish malformed data (1), incompatible version (2), stale sequence (3), invalid state (4) and excessive size (5). Never log payloads, field text, links, tokens or exception chains.
4. If loading fails, compare the installed ABI and APK libraries, JNI class name, protocol version and R8 rules. Rebuild Kotlin and Rust together. For native breakpoints use the [Android Studio debugger](environment.md#editors-and-debugging). Reproduce release-only issues with an optimized build and keep its matching symbols.
5. An app can install `NativeDiagnostics.reporter` at process startup to receive redacted session categories. Keep it nonblocking and independent of the current Activity. No analytics or external crash reporting is configured by default.

When reporting a failure, include the commit, preset, variant, ABI, Android and tool versions, steps, expected result and redacted evidence. Avoid uploading raw traces or device state to public issues.
