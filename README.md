# Rust Native Android Template

Build Android apps in Rust and render them with native Android Views. Rust owns application state, navigation and UI updates. A Kotlin host keeps input, scrolling, accessibility and animation on Android. The starter runs offline with no server, account or API key.

[**Use this template**](https://github.com/kaxonomy/rust-native-android-template/generate) · [Create your first app](docs/development/initialization.md) · [Architecture](ARCHITECTURE.md) · [Agent guide](AGENTS.md)

<p align="center">
  <img src="docs/demo/home.png" width="23%" alt="Dark home screen with a Rust counter and four example destinations">
  <img src="docs/demo/components.png" width="23%" alt="Native Material text input, save button and switches">
  <img src="docs/demo/performance.png" width="23%" alt="Debug metrics over a virtualized list of 10,000 rows">
  <img src="docs/demo/settings.png" width="23%" alt="Settings with the light theme and Iris accent selected">
</p>

Captured from the standard debug app on Android 15. The demo includes a counter and share action, a components gallery, a searchable 10,000-row list, appearance settings, and an About screen with offline license texts.

## Start an app

1. Select **Use this template → Create a new repository**. Clone your new repository and open a terminal at its root. To try the demo unchanged, skip initialization.
2. Install the prerequisites below and run `python scripts/dev.py setup`. Use `python3` or `py -3` if needed.
3. Initialize once. The bare command prompts for your app name, package and author.

```console
python scripts/template/init.py --name "My App" --package com.example.myapp --project my-app --author "Your Name" --remove-demo
python scripts/dev.py run
```

Choose your own permanent application ID. Omit `--remove-demo` to keep the examples, add `--dry-run` to preview, or select `--preset minimal` or `--preset full`. The default is `standard`. Review and commit the generated files. Initialization keeps your Git history and checks that the external Rust dependencies are unchanged.

To offer your own copy as a template, a repository administrator can turn on **Settings → General → Template repository**. See [GitHub's template instructions](https://docs.github.com/en/repositories/creating-and-managing-repositories/creating-a-template-repository).

<!-- application-guide -->
## Development

Install Git, Python 3.11+, [rustup](https://rustup.rs), a native C toolchain, JDK 25 and Android SDK Command-line Tools. Set `JAVA_HOME` and `ANDROID_HOME`. For Android Studio, open `android/`. For VS Code, open the repository root with rust-analyzer. See the [environment guide](docs/development/environment.md) for Windows, macOS and Linux.

```console
python scripts/dev.py setup
python scripts/dev.py doctor
python scripts/dev.py build --abis x86_64
python scripts/dev.py run
```

The first setup and build download toolchains and dependencies. Accept the SDK licenses when prompted. For `run`, connect an authorized device or start an emulator running Android 8.0 or newer. Use `--serial` with multiple devices. Debug installs with a `.debug` suffix. The build compiles Rust automatically and writes `android/app/build/outputs/apk/debug/app-debug.apk`.

### Add your first feature

```console
python scripts/dev.py add-feature settings
python scripts/dev.py add-component task_card
python scripts/dev.py check
python scripts/dev.py run
```

**Open Settings** on Home starts the generated example. Replace its counter with your own typed actions, state and native declarations under `rust/app/src/features/settings/`. The generator registers the route and writes tests and a guide. The component generator creates a reusable Rust composition. Both accept `--dry-run` and refuse collisions.

For an AI-assisted change, give the agent a user journey and observable results. For example, ask it to read [AGENTS.md](AGENTS.md), add an offline reading list with an empty state and a completion toggle, persist it through the storage module, and verify recreation and the minimal build. Review the resulting code, permissions and tests before shipping.

### What lives where

| Change | Starting point |
| --- | --- |
| App ID, title, version, modules and template lineage | [Application manifest](config/template.toml) |
| Routes, actions, screens and shared compositions | [Rust app](rust/app/src/lib.rs) · [Features](docs/development/features.md) · [Components](docs/development/components.md) |
| Palette, type, spacing, motion and launcher assets | [Theming](docs/development/theming.md) |
| Native UI, event types and stable IDs | [Component reference](docs/components/README.md) · [Protocol](docs/architecture/protocol.md) |
| SQLite, HTTP, image loading and links | [Module presets](docs/development/modules.md) · [Storage](rust/storage/README.md) · [Networking](rust/network/README.md) |
| Device services, access policy and permissions | [Platform adapters](docs/development/platform.md) |
| Dependencies and framework fixes | [Maintenance](docs/development/maintenance.md) · [Upgrading](docs/development/upgrading.md) |

### Build and test

| Command after `python scripts/dev.py` | Result |
| --- | --- |
| `check` | Rust formatting, Clippy, Rust and Python tests, Kotlin formatting, Android lint and JVM tests |
| `check --rust-only` | Rust checks without an SDK or emulator |
| `test` · `lint` · `format` | Run local suites, analyze code or write formatting changes |
| `build` | Debug APK for arm64-v8a, armeabi-v7a and x86_64 |
| `build --preset minimal --abis arm64-v8a` | Select modules and one ABI |
| `benchmark` | Measure serialization, reconciliation, list updates and session overhead |
| `benchmark --android --abis arm64-v8a` | AndroidX Macrobenchmark on a connected physical device |
| `release` | Optimized APK, Android App Bundle, R8 mapping and native symbols |
| `clean` | Remove Cargo and Gradle build outputs |

See [testing and debugging](docs/development/testing.md) for instrumentation, [performance](docs/performance/README.md) for measured references and comparison commands, and [release](docs/development/release.md) for signing, checksums and optional publication.

## How it works

A retained ViewModel sends bounded event batches through a serial worker. JNI carries a versioned Postcard message to Rust. The app reducer updates state, then a keyed reconciler emits only the required mutations. The Android renderer applies the resulting frame on the main thread. RecyclerView recycles visible rows, Material controls handle gestures and the editor retains IME composition. [Read the architecture guide](ARCHITECTURE.md).

The [Rust workspace](Cargo.toml) uses Serde, Postcard, JNI, tracing and thiserror. Optional modules use Tokio, Reqwest and Rusqlite. [Android](android/gradle/libs.versions.toml) uses Kotlin, AndroidX Views, Material Components and optional Coil. Gradle invokes cargo-ndk with the pinned NDK. R8 and resource shrinking run on optimized builds.

## Troubleshooting

- **Missing toolchain or SDK package** — Run `python scripts/dev.py doctor`, check environment paths and rerun `setup`. Restart the IDE after changing its environment.
- **No matching device** — Check `adb devices -l`, authorize USB debugging and match the APK ABI to the device. Use `run` to choose a supported ABI automatically.
- **App fails to start** — Check the `NativeSession` and `NativeRuntime` Logcat tags, then rebuild the app and native library together. Verify the [shared fixtures](tests/fixtures).
- **Initialization refused** — Read the reported path and [recovery procedure](docs/development/initialization.md). Preserve local edits. A generated app is initialized once.

[Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Changelog](CHANGELOG.md) · [Apache 2.0](LICENSE) · [Attribution](NOTICE) · [Third-party licenses](docs/licenses/README.md)
