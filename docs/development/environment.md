# Development environment

Use Python 3.11 or later on Linux, macOS, or Windows. If your shell calls it `python3` or `py -3`, use that in the examples. The task runner works from any directory when given the path to `scripts/dev.py`.

1. Install [rustup](https://rustup.rs/) and add its Cargo bin directory to `PATH`. On Windows, install the Visual Studio Build Tools with the C++ workload for Rust host builds. On macOS, install the Xcode command-line tools. On Linux, install a C toolchain.
2. Install a JDK matching `jdk` in [the version catalog](../../android/gradle/libs.versions.toml). Set `JAVA_HOME` to the JDK directory.
3. Install [Android SDK Command-line Tools](https://developer.android.com/tools/sdkmanager) in an Android SDK. Set `ANDROID_HOME` to that SDK directory. Android Studio lists its SDK path in **Tools → SDK Manager**. If you use `ANDROID_SDK_ROOT`, point it at the same SDK.
4. Run these commands from the repository root.

   ```console
   python scripts/dev.py setup
   python scripts/dev.py doctor
   python scripts/dev.py build
   ```

`setup` installs the Rust version, components and Android targets from [rust-toolchain.toml](../../rust-toolchain.toml) and the pinned cargo-ndk, Android platform, build tools and NDK from the version catalog. It uses the SDK Manager's platform-tools package for ADB and downloads Gradle through the committed wrapper. Review any SDK license prompts in the SDK Manager. Use `setup --replace-cargo-ndk` to authorize changing a different cargo-ndk version on your machine.

`doctor` checks the installed tools, Gradle wrapper files and checksum, and lists attached Android devices. An Android device is optional for building and running local tests. For device work, use an emulator in Android Studio's Device Manager or enable USB debugging on your device and accept its authorization prompt.

Set the environment in the terminal you use to start the runner. For example, replace the sample paths with your local installations.

```bash
export JAVA_HOME="/opt/jdk-25"
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-25'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
```

## Commands

Run these with `python scripts/dev.py <command>`. Add `--help` for command-specific flags.

| Command | Action |
| --- | --- |
| `check` | Check Rust and Kotlin formatting, run Clippy and Android lint, and run local tests. |
| `build` | Build the debug APK. Add `--release` to build a release APK. |
| `run` | Build, install, and launch the debug APK on one connected device. |
| `test` | Run Rust, Python and Kotlin local tests. |
| `lint` | Run Clippy and Android lint. |
| `format` | Format Rust and Kotlin source. |
| `clean` | Clean the repository's Cargo `target/` and Gradle build outputs. |
| `benchmark` | Run Rust benchmarks. Add `--android` to run Android macrobenchmarks on a connected device. |
| `release` | Build a release APK and Android App Bundle. Find artifacts under `android/app/build/outputs/`. |
| `init` | Configure a repository created from the template. |
| `add-feature` | Generate a Rust feature. |
| `add-component` | Generate a reusable component. |

Use `--rust-only` with `check`, `test`, `lint`, `format`, or `clean` for Rust work on a host without the Android toolchain. Build commands accept `--abis arm64-v8a,armeabi-v7a,x86_64` to select any of the listed ABIs and `--preset minimal|standard|full` to override the preset from [config/template.toml](../../config/template.toml). For example, use `build --abis x86_64 --preset minimal` for a small emulator build.

`run` chooses the device's first supported template ABI unless you supply `--abis`. Choose a device with `run --serial emulator-5554` or the `ANDROID_SERIAL` environment variable when more than one device is available. Gradle rebuilds Rust from the workspace when native inputs change and packages the resulting library in the APK.

To sign release artifacts, set `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` in your local shell or CI secret store. Use an absolute keystore path. Without these variables, Gradle builds unsigned release artifacts.

## Editors and debugging

- In Android Studio, open the `android/` project. Set **Gradle JDK** to the same JDK as `JAVA_HOME`. Choose the debug variant and use **Debug** for Kotlin breakpoints or **Attach debugger to Android process** after a terminal launch. The debug application ID adds `.debug` to the configured package name.
- For native breakpoints, select the **Dual** or **Native Only** debugger in the Android Studio run configuration. Set breakpoints in the Rust source and check that they resolve when `libnative_bridge.so` loads. The debug build keeps native symbols. Use Logcat for initialization and JNI errors.
- Open the repository root in VS Code with rust-analyzer for Cargo workspace navigation. Use host Rust tests to isolate state and UI declaration behavior. Debug Android Views and JNI from Android Studio.

If device authorization fails, check `adb devices -l` and accept the prompt on the device. If Gradle reports a missing SDK package or unexpected Java version, start with `doctor` and compare your environment to the version catalog.
