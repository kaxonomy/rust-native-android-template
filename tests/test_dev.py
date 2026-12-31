import contextlib
import io
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import call, patch

from scripts import dev


def output(stdout="", stderr="", code=0):
    return subprocess.CompletedProcess([], code, stdout, stderr)


class DevTests(unittest.TestCase):
    def test_cargo_only_check_skips_android_environment(self):
        with patch.object(dev, "cargo") as cargo, patch.object(dev, "gradle") as gradle:
            self.assertEqual(dev.main(["check", "--rust-only"]), 0)
        self.assertEqual(cargo.call_args_list, [
            call("fmt", "--all", "--", "--check"),
            call("clippy", "--locked", "--workspace", "--all-targets", "--all-features", "--", "-D", "warnings"),
            call("test", "--locked", "--workspace", "--all-features"),
        ])
        gradle.assert_not_called()

    def test_android_arguments_are_validated(self):
        for arguments in (
            ["build", "--abis", "arm64-v8a,arm64-v8a"],
            ["build", "--abis", "x86"],
            ["build", "--preset", "unknown"],
            ["test", "--rust-only", "--preset", "full"],
            ["benchmark", "--abis", "x86_64"],
            ["benchmark", "--smoke"],
        ):
            with self.subTest(arguments=arguments), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    dev.main(arguments)
                self.assertEqual(error.exception.code, 2)

    def test_release_passes_validated_abis_and_preset(self):
        with patch.object(dev, "gradle") as gradle:
            self.assertEqual(dev.main(["release", "--abis", "x86_64,arm64-v8a", "--preset", "full"]), 0)
        gradle.assert_called_once_with(
            ":app:assembleRelease", ":app:bundleRelease",
            options=["-Pabis=x86_64,arm64-v8a", "-Ppreset=full"],
        )

    def test_benchmark_smoke_is_explicit_and_never_changes_the_normal_measurement(self):
        with patch.object(dev, "gradle") as gradle:
            dev.main(["benchmark", "--android", "--smoke", "--abis", "x86_64"])
            dev.main(["benchmark", "--android"])
        self.assertEqual(gradle.call_args_list, [
            call(":macrobenchmark:connectedBenchmarkAndroidTest", options=[
                "-Pabis=x86_64",
                "-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.dryRunMode.enable=true",
            ]),
            call(":macrobenchmark:connectedBenchmarkAndroidTest", options=[]),
        ])

    def test_template_delegate_keeps_values_and_status(self):
        arguments = ["--name", "App With Spaces", "--package", "com.example.app"]
        with patch.object(dev, "invoke", return_value=output(code=2)) as invoke:
            self.assertEqual(dev.main(["init", *arguments]), 2)
        invoke.assert_called_once_with(
            [sys.executable, dev.ROOT / "scripts" / "template" / "init.py", *arguments],
            check=False,
        )

    def test_sdk_path_with_spaces_and_conflicting_variables(self):
        with tempfile.TemporaryDirectory(prefix="Android SDK ") as directory:
            root = Path(directory).resolve()
            with patch.dict(os.environ, {"ANDROID_SDK_ROOT": directory}, clear=True):
                self.assertEqual(dev.sdk_root(), root)
            with patch.dict(os.environ, {"ANDROID_HOME": directory, "ANDROID_SDK_ROOT": f"{directory}2"}):
                with self.assertRaisesRegex(dev.DevError, "different SDKs"):
                    dev.sdk_root()

    def test_sdkmanager_uses_latest_or_highest_numbered_installation(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manager = "sdkmanager.bat" if dev.WINDOWS else "sdkmanager"
            for version in ("9.0", "10.2", "old", "7"):
                path = root / "cmdline-tools" / version / "bin" / manager
                path.parent.mkdir(parents=True)
                path.touch()
            self.assertEqual(
                dev.sdkmanager_path(root), root / "cmdline-tools" / "10.2" / "bin" / manager
            )
            latest = root / "cmdline-tools" / "latest" / "bin" / manager
            latest.parent.mkdir(parents=True)
            latest.touch()
            self.assertEqual(dev.sdkmanager_path(root), latest)

    def test_setup_preserves_other_cargo_ndk_without_explicit_replacement(self):
        pins = {"cargoNdk": "4.1.2", "jdk": "25"}
        environment = {"JAVA_HOME": "JDK Path"}
        toolchain = {"channel": "1.101.0", "profile": "minimal", "components": [], "targets": []}
        with (
            patch.object(dev, "android_pins", return_value=pins),
            patch.object(dev, "rust_pins", return_value=toolchain),
            patch.object(dev, "rustup_path", return_value="rustup"),
            patch.object(dev, "gradle_wrapper"),
            patch.object(dev, "sdk_root", return_value=Path("Android SDK")),
            patch.object(dev, "android_environment", return_value=environment),
            patch.object(dev, "jdk_version"),
            patch.object(dev, "missing_sdk_packages", return_value=[]),
            patch.object(dev, "cargo_ndk_version", return_value="4.0.0"),
            patch.object(dev, "invoke") as invoke,
            patch.object(dev, "cargo") as cargo,
            patch.object(dev, "gradle") as gradle,
            contextlib.redirect_stderr(io.StringIO()) as error,
        ):
            self.assertEqual(dev.main(["setup"]), 1)
            self.assertIn("--replace-cargo-ndk", error.getvalue())
        invoke.assert_called_once_with([
            "rustup", "toolchain", "install", "1.101.0", "--no-self-update", "--profile", "minimal",
        ])
        cargo.assert_not_called()
        gradle.assert_not_called()

    def test_device_listing_and_explicit_selection(self):
        with patch.object(dev, "invoke", return_value=output(
            "List of devices attached\r\n"
            "emulator-5554  device model:test\r\n"
            "device2        unauthorized\r\n"
            "device3        device model:physical\r\n\r\n"
        )):
            devices = dev.adb_devices("adb")
        with self.assertRaisesRegex(dev.DevError, "Multiple ADB devices"):
            dev.select_device(devices, None)
        with self.assertRaisesRegex(dev.DevError, "unauthorized"):
            dev.select_device(devices, "device2")
        self.assertEqual(dev.select_device(devices, "emulator-5554"), "emulator-5554")

    def test_run_uses_device_abi_and_generated_application_id(self):
        with (
            patch.object(dev, "android_environment", return_value={"ANDROID_HOME": "Android SDK"}),
            patch.object(dev, "package_name", return_value="com.example.renamed"),
            patch.object(dev, "adb_path", return_value="adb"),
            patch.object(dev, "adb_devices", return_value={"emulator-5554": "device"}),
            patch.object(dev, "gradle") as gradle,
            patch.object(dev, "invoke", side_effect=[
                output("x86_64,x86\n"), output("Starting: Intent\nStatus: ok\n"),
            ]) as invoke,
            contextlib.redirect_stdout(io.StringIO()),
        ):
            self.assertEqual(dev.main(["run", "--serial", "emulator-5554"]), 0)
        gradle.assert_called_once_with(
            ":app:installDebug", options=["-Pabis=x86_64"],
            env={"ANDROID_HOME": "Android SDK", "ANDROID_SERIAL": "emulator-5554"},
        )
        launch = invoke.call_args.args[0]
        self.assertEqual(launch[:3], ["adb", "-s", "emulator-5554"])
        self.assertEqual(launch[-1], "com.example.renamed.debug")

    def test_windows_gradle_uses_batch_wrapper_and_argument_list(self):
        with (
            patch.object(dev, "WINDOWS", True),
            patch.object(dev, "android_environment", return_value={"JAVA_HOME": "C:/Java JDK"}),
            patch.object(dev, "ANDROID", dev.ROOT / "android"),
            patch.object(dev.subprocess, "run", return_value=output()) as child,
            contextlib.redirect_stdout(io.StringIO()),
        ):
            dev.gradle(":app:assembleDebug", options=["-Pabis=x86_64"])
        self.assertEqual(child.call_args.args[0], [
            str(dev.ROOT / "android" / "gradlew.bat"), ":app:assembleDebug", "-Pabis=x86_64",
        ])
        self.assertFalse(child.call_args.kwargs.get("shell", False))


if __name__ == "__main__":
    unittest.main()
