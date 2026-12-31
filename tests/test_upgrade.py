"""Exercise template upgrades with disposable application and upstream trees."""

import os
import shutil
import subprocess
import sys
import tempfile
import tomllib
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CONFIG = "config/template.toml"
RECONCILE = "rust/ui/src/reconcile.rs"
REMOVED = "android/renderer/src/main/res/drawable/old.xml"
ADDED = "android/platform/src/test/kotlin/PolicyTest.kt"
FIXTURE = "tests/fixtures/mount.bin"
BRANDING = "android/app/src/main/res/values/strings.xml"
FEATURE = "rust/app/src/features/reminders.rs"
BRIDGE = "rust/bridge/Cargo.toml"
UPSTREAM_CONFIG = b'''name = "Template"
version = "1.0.0"
demo = true

[template]
original = "1.0.0"
framework = "1.0.0"
initialized = ""

[modules]
'''
APP_CONFIG = b'''name = "Quiet Notes"
package = "net.example.notes"
version = "5.3.1"
demo = false
preset = "minimal"

[template] # provenance
original = "0.8.0"
  framework  =  '1.0.0'  # release
initialized = "2026-06-01"

[modules]
network = false
'''.replace(b"\n", b"\r\n")


@unittest.skipUnless(shutil.which("git"), "local Git is required")
class UpgradeTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="template-upgrade-")
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        self.app = root / "independent app"
        self.upstream = root / "upstream template"
        self.upstream.mkdir()
        self.git("init", "--quiet")

        original = {
            CONFIG: UPSTREAM_CONFIG,
            RECONCILE: b"before\n",
            REMOVED: b"obsolete\n",
            FIXTURE: b"\x00\xff",
            BRANDING: b"starter label\n",
            BRIDGE: b"starter crate\n",
        }
        for path, content in original.items():
            self.write(self.upstream, path, content)
        self.old = self.commit("Version one")
        self.git("tag", "v1")

        for path, content in {
            **original,
            CONFIG: APP_CONFIG,
            BRANDING: b"custom label\n",
            BRIDGE: b"renamed app crate\n",
            FEATURE: b"app feature\n",
        }.items():
            self.write(self.app, path, content)

    def git(self, *args):
        return subprocess.run(
            ["git", "-c", "user.name=Template Test", "-c", "user.email=test@example.invalid",
             "-c", "commit.gpgSign=false", "-c", "core.autocrlf=false", *args],
            cwd=self.upstream, capture_output=True, text=True, timeout=20, check=True,
        ).stdout.strip()

    def write(self, root, path, content):
        target = root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)

    def commit(self, message):
        self.git("add", "-A")
        self.git("commit", "--quiet", "-m", message)
        return self.git("rev-parse", "HEAD")

    def next_version(self):
        self.write(self.upstream, CONFIG, UPSTREAM_CONFIG.replace(b'framework = "1.0.0"', b'framework = "1.1.0"'))
        self.write(self.upstream, RECONCILE, b"fixed\n")
        self.write(self.upstream, ADDED, b"new platform test\n")
        self.write(self.upstream, FIXTURE, b"\x00\x82\xff")
        self.write(self.upstream, BRANDING, b"new starter label\n")
        (self.upstream / REMOVED).unlink()

    def upgrade(self, *options, base="v1", target="HEAD"):
        return subprocess.run(
            [sys.executable, str(ROOT / "scripts/template/upgrade.py"), "--app", str(self.app),
             "--upstream", str(self.upstream), f"--from={base}", f"--to={target}", *options],
            cwd=ROOT, capture_output=True, text=True, timeout=20, check=False,
        )

    def snapshot(self):
        return {file.relative_to(self.app): file.read_bytes() for file in self.app.rglob("*") if file.is_file()}

    def test_preview_apply_and_lineage(self):
        self.next_version()
        new = self.commit("Version two")
        before = self.snapshot()
        preview = self.upgrade(target=new)
        self.assertEqual(preview.returncode, 0, preview.stderr)
        for path in (CONFIG, RECONCILE, REMOVED, ADDED, FIXTURE, BRANDING):
            self.assertIn(path, preview.stdout)
        self.assertIn(f"preserved {BRANDING}", preview.stdout)
        self.assertEqual(self.snapshot(), before)

        applied = self.upgrade("--apply", target=new)
        self.assertEqual(applied.returncode, 0, applied.stderr)
        expected = {**before, Path(RECONCILE): b"fixed\n", Path(ADDED): b"new platform test\n",
                    Path(FIXTURE): b"\x00\x82\xff", Path(CONFIG): APP_CONFIG.replace(b"'1.0.0'", b"'1.1.0'")}
        del expected[Path(REMOVED)]
        self.assertEqual(self.snapshot(), expected)
        lineage = tomllib.loads((self.app / CONFIG).read_text(encoding="utf-8"))["template"]
        self.assertEqual(lineage, {"original": "0.8.0", "framework": "1.1.0", "initialized": "2026-06-01"})
        repeated = self.upgrade("--apply", target=new)
        self.assertIn("records framework 1.1.0", repeated.stderr)
        self.assertNotEqual(repeated.returncode, 0)
        self.assertEqual(self.snapshot(), expected)
        self.assertEqual(self.git("status", "--porcelain"), "")

    def test_local_edit_and_addition_collision_are_preserved(self):
        self.next_version()
        self.commit("Version two")
        self.write(self.app, RECONCILE, b"locally maintained\n")
        before = self.snapshot()
        result = self.upgrade("--apply")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(f"Local change at {RECONCILE}", result.stderr)
        self.assertEqual(self.snapshot(), before)

        self.write(self.app, RECONCILE, b"before\n")
        self.write(self.app, ADDED, b"untracked app test\n")
        before = self.snapshot()
        result = self.upgrade("--apply")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(f"{ADDED} already exists", result.stderr)
        self.assertEqual(self.snapshot(), before)

    def test_build_protocol_and_host_changes_stop_version_advance(self):
        self.next_version()
        blockers = (
            "Cargo.lock",
            BRIDGE,
            "rust/bridge/src/protocol.rs",
            "android/app/src/main/kotlin/dev/rustnative/starter/MainActivity.kt",
            "android/platform/src/notifications/AndroidManifest.xml",
            "android/gradle/libs.versions.toml",
        )
        for path in blockers:
            self.write(self.upstream, path, b"needs app integration\n")
        with (self.upstream / CONFIG).open("ab") as file:
            file.write(b"new_module = false\n")
        self.commit("Version two")
        before = self.snapshot()
        for mode in ("--dry-run", "--apply"):
            with self.subTest(mode=mode):
                result = self.upgrade(mode)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("requires manual integration", result.stderr)
                for path in (*blockers, CONFIG):
                    self.assertIn(f"manual    {path}", result.stdout)
                self.assertIn(f"candidate {FIXTURE}", result.stdout)
                self.assertEqual(self.snapshot(), before)

    def test_wrong_and_unavailable_upstream_revisions_are_rejected(self):
        self.next_version()
        new = self.commit("Version two")
        before = self.snapshot()
        for base, target, error in (
            (new, self.old, "must be an ancestor"),
            (self.old, self.old, "distinct upstream commits"),
            (self.old, "no-local-ref", "Git rev-parse failed"),
            ("--help", new, "Git rev-parse failed"),
        ):
            with self.subTest(base=base, target=target):
                result = self.upgrade("--apply", base=base, target=target)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(error, result.stderr)
        self.assertEqual(self.snapshot(), before)

    @unittest.skipIf(os.name == "nt", "requires Windows developer mode for symlink creation")
    def test_upstream_and_local_links_are_rejected(self):
        self.next_version()
        new = self.commit("Version two")
        self.write(self.app, "personal.rs", b"before\n")
        (self.app / RECONCILE).unlink()
        (self.app / RECONCILE).symlink_to(self.app / "personal.rs")
        before = self.snapshot()
        local_link = self.upgrade("--apply", target=new)
        self.assertNotEqual(local_link.returncode, 0)
        self.assertIn("Refusing to follow a link", local_link.stderr)

        (self.upstream / RECONCILE).unlink()
        (self.upstream / RECONCILE).symlink_to("../Cargo.toml")
        self.commit("Unsupported upstream file type")
        upstream_link = self.upgrade("--apply")
        self.assertNotEqual(upstream_link.returncode, 0)
        self.assertIn(f"manual    {RECONCILE}", upstream_link.stdout)
        self.assertEqual(self.snapshot(), before)
        self.assertTrue((self.app / RECONCILE).is_symlink())

    def test_unsupported_executable_mode_requires_manual_review(self):
        self.next_version()
        self.git("add", "-A")
        self.git("update-index", "--chmod=+x", ADDED)
        self.git("commit", "--quiet", "-m", "Unsupported executable framework file")
        before = self.snapshot()
        result = self.upgrade("--apply")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(f"manual    {ADDED}", result.stdout)
        self.assertEqual(self.snapshot(), before)

    @unittest.skipIf(os.name == "nt", "requires a filename Windows cannot create")
    def test_unsafe_upstream_path_stops_preflight(self):
        self.next_version()
        self.write(self.upstream, "rust/ui/src/unsafe:path.rs", b"unportable path\n")
        self.commit("Version two with an unsupported filename")
        before = self.snapshot()
        result = self.upgrade("--apply")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Unsafe upstream path", result.stderr)
        self.assertEqual(self.snapshot(), before)

    def test_initialized_app_commits_are_rejected_as_upstream(self):
        self.next_version()
        manifest = (self.upstream / CONFIG).read_bytes().replace(b'initialized = ""', b'initialized = "2026-06-01"')
        self.write(self.upstream, CONFIG, manifest)
        self.commit("Generated app with a newer framework")
        before = self.snapshot()
        result = self.upgrade("--apply")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Use source template commits", result.stderr)
        self.assertEqual(self.snapshot(), before)


if __name__ == "__main__":
    unittest.main()
