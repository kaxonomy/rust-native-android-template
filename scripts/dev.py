#!/usr/bin/env python3
"""Cross-platform development commands for the Rust and Android workspace."""

import argparse
import os
import re
import shlex
import shutil
import subprocess
import sys
from pathlib import Path

if sys.version_info < (3, 11):
    sys.exit("Development commands require Python 3.11 or newer.")

import tomllib


ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
WINDOWS = os.name == "nt"
ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
PRESETS = ("minimal", "standard", "full")
TEMPLATE_COMMANDS = {
    "init": ("init.py", "configure a new application"),
    "add-feature": ("add_feature.py", "generate a Rust feature"),
    "add-component": ("add_component.py", "generate a reusable component"),
}
SETUP_HINT = "Run python scripts/dev.py setup to install the pinned tools."


class DevError(Exception):
    """An actionable failure in a development command."""


def read_toml(path):
    try:
        with path.open("rb") as file:
            return tomllib.load(file)
    except (OSError, tomllib.TOMLDecodeError) as error:
        raise DevError(f"Cannot read {path}: {error}") from error


def rust_pins():
    pins = read_toml(ROOT / "rust-toolchain.toml").get("toolchain")
    if not isinstance(pins, dict):
        raise DevError("Set the [toolchain] table in rust-toolchain.toml.")
    if not isinstance(channel := pins.get("channel"), str) or not re.fullmatch(
        r"[0-9]+\.[0-9]+\.[0-9]+", channel
    ):
        raise DevError("Pin an exact Rust release in rust-toolchain.toml.")
    if pins.get("profile") not in ("minimal", "default", "complete"):
        raise DevError("Set the Rust toolchain profile in rust-toolchain.toml.")
    for key in ("components", "targets"):
        values = pins.get(key)
        if not isinstance(values, list) or not all(isinstance(value, str) for value in values):
            raise DevError(f"Set the Rust toolchain {key} array in rust-toolchain.toml.")
    return pins


def android_pins():
    pins = read_toml(ANDROID / "gradle" / "libs.versions.toml").get("versions")
    if not isinstance(pins, dict):
        raise DevError("Set the [versions] table in android/gradle/libs.versions.toml.")
    patterns = {
        "jdk": r"[1-9][0-9]*",
        "sdkPlatform": r"android-[0-9]+(?:\.[0-9]+)?",
        "buildTools": r"[0-9]+\.[0-9]+\.[0-9]+",
        "ndk": r"[0-9]+\.[0-9]+\.[0-9]+",
        "cargoNdk": r"[0-9]+\.[0-9]+\.[0-9]+",
    }
    for key, pattern in patterns.items():
        if not isinstance(pins.get(key), str) or not re.fullmatch(pattern, pins[key]):
            raise DevError(f"Set a valid {key} pin in android/gradle/libs.versions.toml.")
    return pins


def invoke(command, *, cwd=None, env=None, capture=False, timeout=None, check=True):
    command = [str(part) for part in command]
    display = subprocess.list2cmdline(command) if WINDOWS else shlex.join(command)
    if not capture:
        print(f"> {display}", flush=True)
    try:
        result = subprocess.run(
            command,
            cwd=cwd or ROOT,
            env=env,
            capture_output=capture,
            text=True,
            errors="replace",
            timeout=timeout,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise DevError(f"Cannot complete {display}: {error}") from error
    if check and result.returncode:
        output = "\n".join(part.strip() for part in (result.stdout, result.stderr) if part)
        detail = f"\n{output}" if output else ""
        raise DevError(f"{display} exited with status {result.returncode}.{detail}")
    return result


def rustup_path():
    path = shutil.which("rustup")
    if not path:
        raise DevError("Install Rust with rustup from https://rustup.rs and put it on PATH.")
    return path


def cargo_command(*args):
    channel = rust_pins()["channel"]
    return [rustup_path(), "run", channel, "cargo", *args]


def cargo(*args):
    invoke(cargo_command(*args))


def executable(name):
    return f"{name}.exe" if WINDOWS else name


def sdk_root():
    home = os.environ.get("ANDROID_HOME")
    legacy = os.environ.get("ANDROID_SDK_ROOT")
    if not (home or legacy):
        raise DevError("Set ANDROID_HOME to your Android SDK directory.")
    root = Path(home or legacy).expanduser().resolve()
    if home and legacy and Path(legacy).expanduser().resolve() != root:
        raise DevError("ANDROID_HOME and ANDROID_SDK_ROOT point to different SDKs.")
    if not root.is_dir():
        raise DevError(f"Android SDK directory does not exist: {root}")
    return root


def java_home():
    value = os.environ.get("JAVA_HOME")
    if not value:
        raise DevError("Set JAVA_HOME to the JDK directory shown in the version catalog.")
    path = Path(value).expanduser().resolve()
    if not all((path / "bin" / executable(tool)).is_file() for tool in ("java", "javac")):
        raise DevError(f"JAVA_HOME must contain bin/java and bin/javac: {path}")
    return path


def jdk_version(home, expected):
    compiler = home / "bin" / executable("javac")
    result = invoke([compiler, "-version"], capture=True, timeout=30)
    output = (result.stdout or result.stderr).strip()
    if not re.match(rf"^javac {re.escape(expected)}(?:[.\s+-]|$)", output):
        raise DevError(f"Use JDK {expected} for JAVA_HOME. Found {output or 'an unknown version'}.")
    return f"{output} ({home})"


def android_environment():
    env = os.environ.copy()
    root = str(sdk_root())
    env.update(
        JAVA_HOME=str(java_home()),
        ANDROID_HOME=root,
        ANDROID_SDK_ROOT=root,
        RUSTUP_TOOLCHAIN=rust_pins()["channel"],
    )
    return env


def sdk_packages(root, pins):
    ndk = pins["ndk"]
    platform = pins["sdkPlatform"]
    build_tools = pins["buildTools"]
    return {
        "platform-tools": (root / "platform-tools" / executable("adb"),),
        f"platforms;{platform}": (root / "platforms" / platform / "android.jar",),
        f"build-tools;{build_tools}": (
            root / "build-tools" / build_tools / executable("aapt2"),
        ),
        f"ndk;{ndk}": (
            root / "ndk" / ndk / "source.properties",
            root / "ndk" / ndk / ("ndk-build.cmd" if WINDOWS else "ndk-build"),
        ),
    }


def missing_sdk_packages(root, pins):
    return [
        package
        for package, files in sdk_packages(root, pins).items()
        if not all(path.is_file() for path in files)
    ]


def sdkmanager_path(root):
    tool = "sdkmanager.bat" if WINDOWS else "sdkmanager"
    tools = root / "cmdline-tools"
    latest = tools / "latest" / "bin" / tool
    if latest.is_file():
        return latest
    numbered = sorted(
        (
            path for path in tools.glob(f"*/bin/{tool}")
            if path.is_file() and re.fullmatch(r"[0-9]+(?:\.[0-9]+)*", path.parents[1].name)
        ),
        key=lambda path: tuple(map(int, path.parents[1].name.split("."))),
        reverse=True,
    )
    if numbered:
        return numbered[0]
    raise DevError("Install Android SDK Command-line Tools in Android Studio's SDK Manager.")


def gradle_wrapper():
    wrapper = ANDROID / ("gradlew.bat" if WINDOWS else "gradlew")
    wrapper_dir = ANDROID / "gradle" / "wrapper"
    properties = wrapper_dir / "gradle-wrapper.properties"
    for file in (wrapper, wrapper_dir / "gradle-wrapper.jar", properties):
        if not file.is_file():
            raise DevError(f"Restore the committed Gradle wrapper file: {file}")
    if not WINDOWS and not os.access(wrapper, os.X_OK):
        raise DevError(f"Restore the executable bit on {wrapper}.")
    if not re.search(
        r"^distributionSha256Sum=[0-9a-fA-F]{64}$", properties.read_text(), re.MULTILINE
    ):
        raise DevError(f"Pin the Gradle distribution checksum in {properties}.")
    return wrapper


def gradle(*tasks, options=None, env=None):
    options = options or []
    invoke(
        [gradle_wrapper(), *tasks, *options],
        cwd=ANDROID,
        env=android_environment() if env is None else env,
    )


def cargo_ndk_version():
    result = invoke(cargo_command("ndk", "--version"), capture=True, timeout=30, check=False)
    if result.returncode:
        diagnostics = (result.stderr or result.stdout).strip()
        if "no such command: `ndk`" in diagnostics or "no such command: ndk" in diagnostics:
            return None
        raise DevError(f"Cannot inspect cargo-ndk: {diagnostics or result.returncode}")
    output = (result.stdout or result.stderr).strip()
    match = re.fullmatch(r"cargo-ndk\s+(\S+)", output)
    if not match:
        raise DevError(f"Unexpected cargo-ndk version output: {output}")
    return match[1]


def adb_path(root):
    path = root / "platform-tools" / executable("adb")
    if not path.is_file():
        raise DevError(f"Android SDK platform-tools is missing adb. {SETUP_HINT}")
    return path


def adb_devices(adb):
    result = invoke([adb, "devices", "-l"], capture=True, timeout=30)
    rows = result.stdout.splitlines()
    try:
        start = rows.index("List of devices attached")
    except ValueError as error:
        raise DevError("ADB did not return a device list.") from error
    devices = {}
    for row in rows[start + 1 :]:
        if row.strip():
            fields = row.split(maxsplit=1)
            if len(fields) != 2:
                raise DevError(f"Invalid row in ADB device list: {row.strip()}")
            devices[fields[0]] = fields[1]
    return devices


def select_device(devices, serial):
    usable = [
        key for key, details in devices.items()
        if details.split()[0] == "device" and "," not in key
    ]
    if serial:
        if serial in usable:
            return serial
        state = devices.get(serial, "not connected")
        raise DevError(f"ADB device {serial} is unavailable ({state}).")
    if not usable:
        raise DevError("Start an Android emulator or connect and authorize a device with USB debugging.")
    if len(usable) > 1:
        raise DevError("Multiple ADB devices are available. Use --serial or set ANDROID_SERIAL.")
    return usable[0]


def setup(args):
    pins = android_pins()
    toolchain = rust_pins()
    rustup = rustup_path()
    gradle_wrapper()
    root = sdk_root()
    env = android_environment()
    jdk_version(Path(env["JAVA_HOME"]), pins["jdk"])
    packages = missing_sdk_packages(root, pins)
    sdkmanager = sdkmanager_path(root) if packages else None

    install = [
        rustup, "toolchain", "install", toolchain["channel"],
        "--no-self-update", "--profile", toolchain["profile"],
    ]
    for section, option in (("components", "--component"), ("targets", "--target")):
        if toolchain[section]:
            install.extend([option, ",".join(toolchain[section])])
    invoke(install)
    current_version = cargo_ndk_version()
    if current_version != pins["cargoNdk"]:
        if current_version is not None and not args.replace_cargo_ndk:
            raise DevError(
                f"Found cargo-ndk {current_version}, expected {pins['cargoNdk']}. "
                "Run setup --replace-cargo-ndk to replace the existing installation."
            )
        options = ["--force"] if current_version is not None else []
        cargo("install", "--locked", "--version", f"={pins['cargoNdk']}", *options, "cargo-ndk")
        if cargo_ndk_version() != pins["cargoNdk"]:
            raise DevError("Ensure the pinned cargo-ndk executable takes precedence on PATH.")

    if packages:
        # sdkmanager keeps its standard input and prompts for SDK licenses when required.
        invoke([sdkmanager, *packages], env=env)
        if missing := missing_sdk_packages(root, pins):
            raise DevError(f"SDK setup is incomplete. Install {', '.join(missing)} in SDK Manager.")
    gradle("--version", env=env)


def doctor():
    pins = android_pins()
    toolchain = rust_pins()
    channel = toolchain["channel"]
    healthy = True

    def inspect(label, check):
        nonlocal healthy
        try:
            value = check()
        except (DevError, OSError) as error:
            print(f"FAIL {label}: {error}")
            healthy = False
            return None
        print(f"OK   {label}: {value}")
        return value

    def rust_version():
        installed = invoke([rustup_path(), "toolchain", "list"], capture=True, timeout=30)
        if not any(line.split()[0].startswith(f"{channel}-")
                   for line in installed.stdout.splitlines() if line.strip()):
            raise DevError(f"Rust {channel} is missing. {SETUP_HINT}")
        result = invoke(
            [rustup_path(), "run", channel, "rustc", "--version"], capture=True, timeout=30
        )
        return result.stdout.strip()

    def rust_parts():
        for key, command in (("components", "component"), ("targets", "target")):
            result = invoke(
                [rustup_path(), command, "list", "--installed", "--toolchain", channel],
                capture=True, timeout=30,
            )
            installed = result.stdout.splitlines()
            missing = [
                item for item in toolchain[key]
                if not any(part == item or (key == "components" and part.startswith(f"{item}-"))
                           for part in installed)
            ]
            if missing:
                raise DevError(f"Missing {', '.join(missing)}. {SETUP_HINT}")
        return ", ".join([*toolchain["components"], *toolchain["targets"]])

    def ndk_version():
        found = cargo_ndk_version()
        if found != pins["cargoNdk"]:
            hint = SETUP_HINT if found is None else "Run setup --replace-cargo-ndk to replace it."
            raise DevError(f"Expected cargo-ndk {pins['cargoNdk']}, found {found or 'none'}. {hint}")
        return found

    def verify_sdk(root):
        if missing := missing_sdk_packages(root, pins):
            raise DevError(f"Missing {', '.join(missing)}. {SETUP_HINT}")
        return ", ".join(sdk_packages(root, pins))

    inspect("Gradle wrapper", gradle_wrapper)
    inspect("JDK", lambda: jdk_version(java_home(), pins["jdk"]))
    if inspect("Rust", rust_version):
        inspect("Rust components and targets", rust_parts)
        inspect("cargo-ndk", ndk_version)
    if root := inspect("Android SDK", sdk_root):
        inspect("SDK packages", lambda: verify_sdk(root))
        if adb := inspect("ADB", lambda: adb_path(root)):
            devices = inspect(
                "Android device inventory",
                lambda: ", ".join(f"{serial} ({state})" for serial, state in adb_devices(adb).items())
                or "no attached devices",
            )
            if devices == "no attached devices":
                print("INFO Start an emulator or connect a device for run.")
    return 0 if healthy else 1


def abi_option(value):
    items = value.split(",")
    if len(set(items)) != len(items) or any(item not in ABIS for item in items):
        raise argparse.ArgumentTypeError(f"Choose distinct ABIs from {', '.join(ABIS)}.")
    return value


def gradle_options(args, abi=None):
    options = []
    if abis := args.abis or abi:
        options.append(f"-Pabis={abis}")
    if args.preset:
        options.append(f"-Ppreset={args.preset}")
    return options


def package_name():
    package = read_toml(ROOT / "config" / "template.toml").get("package")
    if not isinstance(package, str) or not re.fullmatch(
        r"[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+", package
    ):
        raise DevError("Set an Android package with at least two lowercase identifiers in config/template.toml.")
    return package


def run_app(args):
    package = package_name()
    env = android_environment()
    adb = adb_path(Path(env["ANDROID_HOME"]))
    serial = select_device(adb_devices(adb), args.serial or env.get("ANDROID_SERIAL"))
    device = [adb, "-s", serial]
    env["ANDROID_SERIAL"] = serial
    result = invoke(
        [*device, "shell", "getprop", "ro.product.cpu.abilist"], capture=True, timeout=30
    )
    supported = result.stdout.strip().split(",")
    requested = args.abis.split(",") if args.abis else ABIS
    abi = next((value for value in supported if value in requested), None)
    if abi is None:
        raise DevError("The device does not support any of the requested template ABIs.")
    gradle(":app:installDebug", options=gradle_options(args, abi), env=env)
    result = invoke(
        [*device, "shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
         "-c", "android.intent.category.LAUNCHER", f"{package}.debug"],
        capture=True, timeout=60,
    )
    if "Status: ok" not in result.stdout.splitlines():
        raise DevError(f"Could not launch {package}.debug: {(result.stdout + result.stderr).strip()}")
    print(result.stdout.strip())


def rust_lint():
    cargo("clippy", "--locked", "--workspace", "--all-targets", "--all-features", "--", "-D", "warnings")


def tests(args):
    cargo("test", "--locked", "--workspace", "--all-features")
    if not args.rust_only:
        invoke([sys.executable, "-m", "unittest", "discover", "-s", "tests"])


def dispatch(args):
    options = gradle_options(args) if hasattr(args, "abis") else []
    match args.command:
        case "setup":
            setup(args)
        case "doctor":
            return doctor()
        case "check":
            cargo("fmt", "--all", "--", "--check")
            rust_lint()
            tests(args)
            if not args.rust_only:
                gradle("ktfmtCheck", "lintDebug", "testDebugUnitTest", options=options)
        case "build":
            task = ":app:assembleRelease" if args.release else ":app:assembleDebug"
            gradle(task, options=options)
        case "run":
            run_app(args)
        case "test":
            tests(args)
            if not args.rust_only:
                gradle("testDebugUnitTest", options=options)
        case "lint":
            rust_lint()
            if not args.rust_only:
                gradle("lintDebug", options=options)
        case "format":
            cargo("fmt", "--all")
            if not args.rust_only:
                gradle("ktfmtFormat")
        case "clean":
            cargo("clean", "--target-dir", ROOT / "target")
            if not args.rust_only:
                gradle("clean")
        case "benchmark":
            if args.android:
                if args.smoke:
                    options.append("-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.dryRunMode.enable=true")
                gradle(":macrobenchmark:connectedBenchmarkAndroidTest", options=options)
            else:
                cargo("bench", "--locked", "-p", "native-bridge", "--bench", "runtime")
        case "release":
            gradle(":app:assembleRelease", ":app:bundleRelease", options=options)
    return 0


def make_parser():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    commands = parser.add_subparsers(dest="command", required=True)
    descriptions = {
        "setup": "install the pinned development tools",
        "doctor": "inspect the environment and connected Android devices",
        "check": "check formatting, lint and test",
        "build": "build a debug or release APK",
        "run": "install and launch the debug APK on a device",
        "test": "run Rust, Python and Android local tests",
        "lint": "run Clippy and Android lint",
        "format": "format Rust and Kotlin source files",
        "clean": "clean workspace build outputs",
        "benchmark": "run host benchmarks or Android macrobenchmarks",
        "release": "build a release APK and Android App Bundle",
    }
    for name, description in descriptions.items():
        command = commands.add_parser(name, help=description, description=description, allow_abbrev=False)
        if name in {"check", "test", "lint", "format", "clean"}:
            command.add_argument("--rust-only", action="store_true", help="run only the Rust steps")
        if name in {"check", "build", "run", "test", "lint", "benchmark", "release"}:
            command.add_argument("--abis", type=abi_option, metavar="ABI[,ABI...]",
                                 help=f"select Android ABIs ({', '.join(ABIS)})")
            command.add_argument("--preset", choices=PRESETS, help="override the Android build preset")
        if name == "setup":
            command.add_argument("--replace-cargo-ndk", action="store_true",
                                 help="replace another installed cargo-ndk version")
        if name == "build":
            command.add_argument("--release", action="store_true", help="build the release APK")
        if name == "run":
            command.add_argument("--serial", help="select an ADB device instead of ANDROID_SERIAL")
        if name == "benchmark":
            command.add_argument("--android", action="store_true", help="run on the attached Android device")
            command.add_argument("--smoke", action="store_true",
                                 help="exercise each Android benchmark once in AndroidX dry-run mode")
    for name, (_, description) in TEMPLATE_COMMANDS.items():
        commands.add_parser(name, help=description)
    return parser


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    try:
        if argv and argv[0] in TEMPLATE_COMMANDS:
            script, _ = TEMPLATE_COMMANDS[argv[0]]
            return invoke([sys.executable, ROOT / "scripts" / "template" / script, *argv[1:]],
                          check=False).returncode
        parser = make_parser()
        args = parser.parse_args(argv)
        if args.command == "benchmark" and args.smoke and not args.android:
            parser.error("--smoke requires --android.")
        if getattr(args, "abis", None) or getattr(args, "preset", None):
            host_only = getattr(args, "rust_only", False) or (
                args.command == "benchmark" and not args.android
            )
            if host_only:
                parser.error("--abis and --preset apply only to Android commands.")
        return dispatch(args)
    except (DevError, OSError) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\nInterrupted.", file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
