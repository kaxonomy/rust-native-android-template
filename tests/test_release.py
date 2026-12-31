import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from scripts.release import verify
from tests.test_apk import badging, elf64


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory(prefix="release-test-")
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)
        self.apk = self.root / "renamed-unsigned.apk"
        self.bundle = self.root / "app-release.aab"
        self.mapping = self.root / verify.MAPPING
        self.symbols = self.root / verify.SYMBOLS
        self.symbol = "x86_64/libnative_bridge.so.dbg"
        self.mapping.write_bytes(b"com.example.Main -> a:\n")
        self.bundle_entries = {
            "BundleConfig.pb": b"config",
            "base/manifest/AndroidManifest.xml": b"manifest",
            "base/resources.pb": b"resources",
            "base/dex/classes.dex": b"dex bytes",
            "base/lib/x86_64/libnative_bridge.so": elf64(),
            verify.BUNDLE_MAPPING: self.mapping.read_bytes(),
            verify.BUNDLE_SYMBOLS + self.symbol: elf64(),
        }
        self.write_zip(self.apk, {"classes.dex": b"dex bytes", "lib/x86_64/libnative_bridge.so": elf64()})
        self.write_zip(self.bundle, self.bundle_entries)

    def write_zip(self, path, files):
        with ZipFile(path, "w") as archive:
            for name, data in files.items():
                archive.writestr(name, data)

    def check_bundle(self):
        with ZipFile(self.apk) as apk, ZipFile(self.bundle) as bundle:
            verify.verify_bundle(apk, bundle, self.mapping)

    def test_gradle_metadata_selects_one_safe_release_apk(self):
        metadata = self.root / "apk" / "release" / "output-metadata.json"
        metadata.parent.mkdir(parents=True)
        data = {"variantName": "release", "artifactType": {"type": "APK"},
                "elements": [{"type": "SINGLE", "outputFile": self.apk.name}]}
        metadata.write_text(json.dumps(data), encoding="utf-8")
        self.assertEqual(verify.apk_filename(self.root), self.apk.name)
        for name in ("../../other.apk", r"folder\other.apk", "/other.apk", "missing.aab"):
            with self.subTest(name=name):
                data["elements"][0]["outputFile"] = name
                metadata.write_text(json.dumps(data), encoding="utf-8")
                with self.assertRaisesRegex(verify.dev.DevError, "Expected one release APK"):
                    verify.apk_filename(self.root)

    def test_bundle_matches_r8_mapping_dex_and_native_libraries(self):
        self.check_bundle()
        for entry, error in (
            (verify.BUNDLE_MAPPING, "R8 mapping"),
            ("base/dex/classes.dex", "classes.dex differs"),
            ("base/lib/x86_64/libnative_bridge.so", "libnative_bridge.so differs"),
        ):
            with self.subTest(entry=entry):
                self.write_zip(self.bundle, {**self.bundle_entries, entry: b"stale output"})
                with self.assertRaisesRegex(verify.dev.DevError, error):
                    self.check_bundle()

    def test_bundle_manifest_must_match_apk_metadata(self):
        metadata, permissions = verify.check_apk.read_badging(badging("release"))
        report = {**metadata, "platform_permissions": permissions}
        temporary_apk = self.root / "base.apk"
        expected = subprocess.CompletedProcess([], 0, badging("release"), "")
        other = subprocess.CompletedProcess([], 0, badging("release").replace("versionCode='5'", "versionCode='6'"), "")
        with ZipFile(self.bundle) as bundle, patch.object(verify.dev, "invoke", side_effect=[expected, other]):
            verify.verify_bundle_metadata(bundle, report, "aapt2", temporary_apk)
            with ZipFile(temporary_apk) as proto_apk:
                self.assertEqual(proto_apk.read("AndroidManifest.xml"), b"manifest")
            with self.assertRaisesRegex(verify.dev.DevError, "App Bundle version_code"):
                verify.verify_bundle_metadata(bundle, report, "aapt2", temporary_apk)

    def test_embedded_full_symbols_can_generate_the_distribution_zip(self):
        details = [("abc", True), ("abc", False)]
        with ZipFile(self.bundle) as bundle, patch.object(verify, "elf_details", side_effect=details):
            verify.verify_symbols(bundle, self.symbols, ["x86_64"], "readelf", self.root / "native.elf")
        with ZipFile(self.symbols) as symbols:
            self.assertEqual(symbols.namelist(), [self.symbol])
            self.assertEqual(symbols.read(self.symbol), elf64())

    def test_symbols_reject_stale_zip_missing_abi_and_mismatched_build_id(self):
        self.write_zip(self.symbols, {self.symbol: elf64() + b"stale"})
        scratch = self.root / "native.elf"
        with ZipFile(self.bundle) as bundle:
            with self.assertRaisesRegex(verify.dev.DevError, "symbols ZIP differs"):
                verify.verify_symbols(bundle, self.symbols, ["x86_64"], "readelf", scratch)
            self.write_zip(self.symbols, {self.symbol: elf64()})
            with self.assertRaisesRegex(verify.dev.DevError, "FULL native debug symbols for arm64-v8a"):
                verify.verify_symbols(bundle, self.symbols, ["arm64-v8a", "x86_64"], "readelf", scratch)
            for details, error in (
                ([("abc", True), ("123", False)], "no matching GNU build ID"),
                ([("abc", False), ("abc", False)], "Missing DWARF line table"),
            ):
                with self.subTest(error=error), patch.object(verify, "elf_details", side_effect=details):
                    with self.assertRaisesRegex(verify.dev.DevError, error):
                        verify.verify_symbols(bundle, self.symbols, ["x86_64"], "readelf", scratch)

    def test_signed_apk_certificate_pins_bundle_verification(self):
        apksigner = self.root / "lib" / "apksigner.jar"
        apksigner.parent.mkdir()
        apksigner.touch()
        apk_result = subprocess.CompletedProcess([], 0, "-----BEGIN CERTIFICATE-----\nQUJD\n-----END CERTIFICATE-----\n", "")
        store_result = subprocess.CompletedProcess([], 0, "", "")
        for status in ("jar verified.", "jar is unsigned."):
            bundle_result = subprocess.CompletedProcess([], 0, status, "")
            with self.subTest(status=status), patch.object(
                verify.dev, "invoke", side_effect=[apk_result, store_result, bundle_result]
            ) as invoke:
                if status == "jar verified.":
                    verify.verify_signatures(self.apk, self.bundle, True, self.root, self.root, self.root)
                    command = invoke.call_args.args[0]
                    self.assertIn("-strict", command)
                    self.assertIn(self.root / "app-bundle-verification.p12", command)
                    self.assertEqual(command[-2:], [self.bundle, "release"])
                else:
                    with self.assertRaisesRegex(verify.dev.DevError, "signature verification was incomplete"):
                        verify.verify_signatures(self.apk, self.bundle, True, self.root, self.root, self.root)

    def test_publication_checksums_and_preserves_existing_artifacts(self):
        stage = self.root / "stage"
        stage.mkdir()
        (stage / verify.MAPPING).write_bytes(b"abc")
        output = self.root / "release"
        verify.publish(stage, output)
        self.assertEqual((output / verify.CHECKSUMS).read_text(encoding="ascii"),
                         "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  mapping.txt\n")
        verify.publish(stage, output)
        (output / "notes.txt").write_bytes(b"preserve")
        (stage / verify.MAPPING).write_bytes(b"new mapping")
        with self.assertRaisesRegex(verify.dev.DevError, "Release output already exists"):
            verify.publish(stage, output)
        self.assertEqual((output / verify.MAPPING).read_bytes(), b"abc")
        self.assertEqual((output / "notes.txt").read_bytes(), b"preserve")


if __name__ == "__main__":
    unittest.main()
