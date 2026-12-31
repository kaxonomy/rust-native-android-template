import contextlib
import io
import json
import os
import struct
import subprocess
import tempfile
import unittest
import warnings
from pathlib import Path
from unittest.mock import call, patch
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

from scripts.test import check_apk


def elf64(machine=62, alignment=16_384, address=0):
    ident = b"\x7fELF\x02\x01\x01" + bytes(9)
    header = struct.pack("<16sHHIQQQIHHHHHH", ident, 3, machine, 1, 0, 64, 0,
                         0, 64, 56, 1, 0, 0, 0)
    load = struct.pack("<IIQQQQQQ", 1, 5, 0, address, 0, 120, 120, alignment)
    return header + load


def elf32():
    ident = b"\x7fELF\x01\x01\x01" + bytes(9)
    header = struct.pack("<16sHHIIIIIHHHHHH", ident, 3, 40, 1, 0, 52, 0,
                         0, 52, 32, 1, 0, 0, 0)
    load = struct.pack("<IIIIIIII", 1, 0, 0, 0, 84, 84, 5, 4096)
    return header + load


def badging(variant, permissions=()):
    suffix = f".{variant}" if variant != "release" else ""
    version_suffix = f"-{variant}" if suffix else ""
    return (
        f"package: name='com.example.test{suffix}' versionCode='5' "
        f"versionName='2.0{version_suffix}' compileSdkVersion='37'\n"
        "minSdkVersion:'26'\n"
        "targetSdkVersion:'37'\n"
        f"uses-permission: name='com.example.test{suffix}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'\n"
        + "".join(f"uses-permission: name='{name}'\n" for name in permissions)
    )


def output(stdout):
    return subprocess.CompletedProcess([], 0, stdout, "")


class ApkChecks(unittest.TestCase):
    def setUp(self):
        folder = self.enterContext(tempfile.TemporaryDirectory(prefix="APK check "))
        self.root = Path(folder).resolve()
        self.apk = self.root / "example app.apk"
        config = self.root / "config"
        config.mkdir()
        self.template = config / "template.toml"
        self.template.write_text(
            'package = "com.example.test"\nversion = "2.0"\nversion_code = 5\npreset = "standard"\n',
            encoding="utf-8",
        )
        (config / "defaults.toml").write_text(
            '[profiles]\nminimal = []\nstandard = ["storage", "images"]\n'
            'full = ["storage", "images", "network", "links"]\n',
            encoding="utf-8",
        )
        self.tools = self.root / "build-tools" / "37.0.0"
        self.tools.mkdir(parents=True)
        self.aapt2 = self.tools / check_apk.dev.executable("aapt2")
        self.zipalign = self.tools / check_apk.dev.executable("zipalign")
        self.aapt2.touch()
        self.zipalign.touch()
        self.enterContext(patch.object(check_apk.dev, "ROOT", self.root))
        self.enterContext(patch.object(check_apk.dev, "android_pins", return_value={
            "buildTools": "37.0.0", "minSdk": "26", "targetSdk": "37", "compileSdk": "37",
        }))
        self.enterContext(patch.dict(os.environ, {
            "ANDROID_HOME": str(self.root), "ANDROID_SDK_ROOT": str(self.root),
        }))
        self.invoke = self.enterContext(patch.object(check_apk.dev, "invoke"))

    def write_apk(self, *libraries, compression=ZIP_STORED):
        with ZipFile(self.apk, "w", compression=compression) as archive:
            for name, content in libraries:
                archive.writestr(name, content)

    def test_default_preset_json_sizes_and_debug_metadata(self):
        self.write_apk(("lib/x86_64/libnative_bridge.so", elf64(alignment=4096)))
        self.invoke.return_value = output(badging("debug"))
        with contextlib.redirect_stdout(io.StringIO()) as stdout:
            self.assertEqual(check_apk.main([str(self.apk), "--abis", "x86_64", "--json"]), 0)
        report = json.loads(stdout.getvalue())
        self.assertEqual(report["application_id"], "com.example.test.debug")
        self.assertEqual(report["version_name"], "2.0-debug")
        self.assertEqual(report["preset"], "standard")
        self.assertEqual(report["configured_modules"], ["images", "storage"])
        self.assertEqual(report["platform_permissions"], [])
        self.assertEqual(report["apk_bytes"], self.apk.stat().st_size)
        self.assertEqual(report["native_libraries"], [{
            "path": "lib/x86_64/libnative_bridge.so",
            "abi": "x86_64",
            "compressed_bytes": 120,
            "uncompressed_bytes": 120,
        }])
        self.invoke.assert_called_once_with(
            [self.aapt2, "dump", "badging", self.apk], capture=True, timeout=30,
        )

    def test_preset_module_overrides_and_unexpected_permission(self):
        with self.template.open("a", encoding="utf-8") as template:
            template.write("\n[modules]\nnetwork = false\nnotifications = true\n")
        self.write_apk(("lib/x86_64/libnative_bridge.so", elf64()))
        permission = "android.permission.POST_NOTIFICATIONS"
        self.invoke.return_value = output(badging("debug", [permission]))
        report = check_apk.verify(self.apk, ["x86_64"], "full", "debug")
        self.assertEqual(report["configured_modules"], ["images", "links", "notifications", "storage"])
        self.assertEqual(report["platform_permissions"], [permission])
        for permissions in ([], [permission, "android.permission.CAMERA"]):
            with self.subTest(permissions=permissions):
                self.invoke.return_value = output(badging("debug", permissions))
                with self.assertRaisesRegex(check_apk.dev.DevError, "platform permissions"):
                    check_apk.verify(self.apk, ["x86_64"], "full", "debug")

    def test_release_and_benchmark_use_pinned_zipalign(self):
        self.write_apk(
            ("lib/arm64-v8a/libnative_bridge.so", elf64(machine=183)),
            ("lib/armeabi-v7a/libnative_bridge.so", elf32()),
        )
        for variant, package in (("release", "com.example.test"),
                                 ("benchmark", "com.example.test.benchmark")):
            with self.subTest(variant=variant):
                self.invoke.reset_mock()
                self.invoke.side_effect = [
                    output(badging(variant)),
                    output("Verifying alignment of example app.apk\nVerification successful\n"),
                ]
                report = check_apk.verify(self.apk, ["armeabi-v7a", "arm64-v8a"], "minimal", variant)
                self.assertEqual(report["application_id"], package)
                self.assertEqual(self.invoke.call_args_list, [
                    call([self.aapt2, "dump", "badging", self.apk], capture=True, timeout=30),
                    call([self.zipalign, "-c", "-P", "16", "-v", "4", self.apk],
                         capture=True, timeout=30),
                ])

    def test_rejects_wrong_or_malformed_badging(self):
        self.write_apk(("lib/x86_64/libnative_bridge.so", elf64()))
        for listing, error in (
            (badging("release"), "application_id"),
            (badging("debug").replace("versionCode='5'", "versionCode='6'"), "version_code"),
            (badging("debug").replace("targetSdkVersion:'37'", "targetSdkVersion:'36'"), "target_sdk"),
            (badging("debug").replace("minSdkVersion:'26'\n", ""), "minSdkVersion"),
            (badging("debug") + "uses-permission: broken\n", "Malformed permission"),
        ):
            with self.subTest(error=error):
                self.invoke.return_value = output(listing)
                with self.assertRaisesRegex(check_apk.dev.DevError, error):
                    check_apk.verify(self.apk, ["x86_64"], "minimal", "debug")

    def test_rejects_missing_extra_misplaced_and_duplicate_bridges(self):
        bridge = ("lib/x86_64/libnative_bridge.so", elf64())
        for entries, error in (
            ([], "Missing libnative_bridge.so"),
            ([bridge, ("lib/arm64-v8a/libother.so", b"extra")], "Unexpected APK native entry"),
            ([bridge, ("assets/libnative_bridge.so", elf64())], "Unexpected native bridge path"),
            ([bridge, bridge], "Duplicate APK entry"),
            ([("lib/x86_64/libnative_bridge.so", elf64(machine=183))], "shared ELF library"),
        ):
            with self.subTest(error=error), warnings.catch_warnings():
                warnings.filterwarnings("ignore", message="Duplicate name:")
                self.write_apk(*entries)
                with self.assertRaisesRegex(check_apk.dev.DevError, error):
                    check_apk.check_native(self.apk, ["x86_64"], False)

    def test_rejects_invalid_elf_and_packaging_alignment(self):
        for content, compression, error in (
            (elf64(alignment=4096), ZIP_STORED, "16 KiB ELF alignment"),
            (elf64(alignment=24_576), ZIP_STORED, "16 KiB ELF alignment"),
            (elf64(address=4096), ZIP_STORED, "16 KiB ELF alignment"),
            (elf64()[:64], ZIP_STORED, "Invalid ELF program header table"),
            (elf64(), ZIP_DEFLATED, "must be uncompressed"),
        ):
            with self.subTest(error=error, compression=compression):
                self.write_apk(("lib/x86_64/libnative_bridge.so", content), compression=compression)
                with self.assertRaisesRegex(check_apk.dev.DevError, error):
                    check_apk.check_native(self.apk, ["x86_64"], True)

    def test_missing_tools_and_zipalign_result_are_failures(self):
        self.write_apk(("lib/x86_64/libnative_bridge.so", elf64()))
        self.invoke.return_value = output(badging("release"))
        self.zipalign.unlink()
        with self.assertRaisesRegex(check_apk.dev.DevError, "Missing pinned Android SDK tool: .*zipalign"):
            check_apk.verify(self.apk, ["x86_64"], "minimal", "release")
        self.zipalign.touch()
        self.invoke.side_effect = [output(badging("release")), output("")]
        with self.assertRaisesRegex(check_apk.dev.DevError, "Missing verification result"):
            check_apk.verify(self.apk, ["x86_64"], "minimal", "release")

    def test_malformed_archive_fails_cli_without_json(self):
        self.apk.write_bytes(b"not a ZIP")
        self.invoke.return_value = output(badging("debug"))
        with contextlib.redirect_stdout(io.StringIO()) as stdout, contextlib.redirect_stderr(io.StringIO()) as stderr:
            self.assertEqual(check_apk.main([str(self.apk), "--abis", "x86_64", "--json"]), 1)
        self.assertEqual(stdout.getvalue(), "")
        self.assertIn("zip file", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
