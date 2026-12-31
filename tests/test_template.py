"""Exercise the public CLI and file recovery on disposable sources."""

import contextlib
import hashlib
import io
import json
import os
import subprocess
import sys
import tempfile
import tomllib
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts.template import common
from tests.project_copy import ROOT, project_copy

APP = Path("rust/app/Cargo.toml")
CONFIG = Path("config/template.toml")
SOURCE = Path("android/app/src/main/kotlin")
DEFAULTS = tomllib.loads((ROOT / CONFIG).read_text(encoding="utf-8"))


def fingerprint(project):
    return {
        path.relative_to(project): hashlib.sha256(path.read_bytes()).hexdigest()
        for path in project.rglob("*") if path.is_file() and "__pycache__" not in path.parts
    }


def initialize(directory, *options, package="org.example.skyline", name="Skyline"):
    return subprocess.run(
        [sys.executable, "scripts/template/init.py", "--name", name, "--package", package,
         "--author", "Order & Co.", *options],
        cwd=directory, text=True, capture_output=True, timeout=240, check=False,
        env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"},
    )


@unittest.skipIf(DEFAULTS["template"]["initialized"], "fresh-template fixture")
class InitializationTests(unittest.TestCase):
    def test_preview_and_existing_files(self):
        with project_copy() as project:
            before = fingerprint(project)
            dry = initialize(project, "--dry-run", "--remove-demo")
            self.assertEqual(dry.returncode, 0, dry.stderr)
            self.assertIn("update Cargo.lock", dry.stdout)
            self.assertEqual(fingerprint(project), before)
            collision = project / SOURCE / "org/example/skyline/MainActivity.kt"
            collision.parent.mkdir(parents=True)
            collision.write_text("keep this work", encoding="utf-8")
            before = fingerprint(project)
            self.assertNotEqual(initialize(project).returncode, 0)
            self.assertEqual(fingerprint(project), before)

    def test_prevents_path_collisions_and_keyword_packages(self):
        with project_copy() as project:
            before = fingerprint(project)
            for package in ("one", "com.2start", "org.foo-bar.app", "app...test", "com.fun.app",
                            "dev.rustnative.renderer", "org.foo\\..\\", "com.con", "com.Example", "../a"):
                with self.subTest(package=package):
                    self.assertNotEqual(initialize(project, package=package).returncode, 0)
            for project_name in ("../snap", "native-ui", "serde", "abc//def", "box", "Foo"):
                with self.subTest(project_name=project_name):
                    self.assertNotEqual(initialize(project, "--project", project_name).returncode, 0)
            for name in ("   ", "newline\nname", "foo\u202ebar", "a" * 81):
                self.assertNotEqual(initialize(project, name=name).returncode, 0)
            self.assertEqual(fingerprint(project), before)

    def test_keeps_demo_and_preserves_metadata_and_original_notices(self):
        with project_copy() as project:
            originals = {path: (project / path).read_bytes() for path in ("LICENSE", "NOTICE")}
            repo = project / ".git"
            repo.mkdir()
            (repo / "config").write_bytes(b"local configuration")
            result = initialize(project, name='Café & "Tea" 50%')
            self.assertEqual(result.returncode, 0, result.stderr)
            config = tomllib.loads((project / CONFIG).read_text(encoding="utf-8"))
            self.assertEqual(config["name"], 'Café & "Tea" 50%')
            self.assertEqual(config["author"], "Order & Co.")
            self.assertEqual(config["project"], "cafe-tea-50")
            self.assertTrue(config["template"]["initialized"])
            for key in ("framework", "original"):
                self.assertEqual(config["template"][key], DEFAULTS["template"][key])
            self.assertTrue(config["demo"])
            self.assertEqual((repo / "config").read_bytes(), b"local configuration")
            for path, content in originals.items():
                self.assertEqual((project / path).read_bytes(), content)
            self.assertTrue((project / "rust/app/src/demo/mod.rs").exists())
            for path in ("Cargo.lock", APP, "rust/bridge/Cargo.toml"):
                self.assertIn(config["project"], (project / path).read_text(encoding="utf-8"))
            self.assertIn("Café", (project / "README.md").read_text(encoding="utf-8"))
            new = project / SOURCE / "org/example/skyline/MainActivity.kt"
            self.assertIn("package org.example.skyline", new.read_text(encoding="utf-8"))
            self.assertFalse((project / SOURCE.joinpath(*DEFAULTS["package"].split(".")) / new.name).exists())
            before = fingerprint(project)
            self.assertNotEqual(initialize(project, "--remove-demo").returncode, 0)
            self.assertEqual(fingerprint(project), before)

    def test_modified_demo_refuses_removal(self):
        with project_copy() as project:
            page = project / "rust/app/src/demo/mod.rs"
            page.write_bytes(page.read_bytes() + b"// local customization\n")
            before = fingerprint(project)
            result = initialize(project, "--remove-demo")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("modified", result.stderr)
            self.assertEqual(fingerprint(project), before)

    def test_modified_app_composition_refuses_demo_removal(self):
        with project_copy() as project:
            entry = project / "rust/app/src/lib.rs"
            source = entry.read_text(encoding="utf-8")
            entry.write_text(
                source.replace("mod demo;\n", "mod demo;\npub mod account;\n", 1),
                encoding="utf-8",
            )
            entry.with_name("account.rs").write_text("pub const ACTIVE: bool = true;\n", encoding="utf-8")
            before = fingerprint(project)
            result = initialize(project, "--remove-demo")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("App composition changed", result.stderr)
            self.assertEqual(fingerprint(project), before)

    def test_demo_index_cannot_remove_unrelated_sources(self):
        with project_copy() as project:
            index = project / "scripts/template/demo-files.json"
            records = json.loads(index.read_bytes())
            records["NOTICE"] = hashlib.sha256((project / "NOTICE").read_bytes()).hexdigest()
            index.write_text(json.dumps(records), encoding="utf-8")
            before = fingerprint(project)
            result = initialize(project, "--remove-demo")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("unexpected demo source NOTICE", result.stderr)
            self.assertEqual(fingerprint(project), before)

    def test_blank_preserves_untracked_files_and_rewrites_only_application_namespace(self):
        with project_copy() as project:
            page = project / "rust/app/src/demo/personal-notes.md"
            page.write_bytes(b"private notes")
            result = initialize(project, "--remove-demo", "--preset", "minimal",
                                name="灯台", package="org.example.lighthouse")
            self.assertEqual(result.returncode, 0, result.stderr)
            config = tomllib.loads((project / CONFIG).read_text(encoding="utf-8"))
            self.assertEqual(config["project"], "lighthouse")
            self.assertEqual(config["preset"], "minimal")
            self.assertFalse(config["demo"])
            self.assertEqual(list(page.parent.iterdir()), [page])
            self.assertEqual(page.read_bytes(), b"private notes")
            self.assertFalse(list((project / "android/app/src").rglob("NativeAppTest.kt")))
            self.assertTrue(list((project / "android/app/src").rglob("ViewAssertions.kt")))
            macro = project / "android/macrobenchmark/src"
            self.assertFalse(list(macro.rglob("PerformanceListBenchmark.kt")))
            self.assertTrue(list(macro.rglob("AppBenchmark.kt")))
            for path in (project / "android/app/src").rglob("*.kt"):
                self.assertTrue(path.read_text(encoding="utf-8").startswith("package org.example.lighthouse"))
            self.assertTrue(list((project / "android/renderer/src").rglob("NativeBridge.kt")))
            self.assertNotIn("demo", tomllib.loads((project / APP).read_text(encoding="utf-8"))["features"])
            self.assertIn("starter.rs", (project / "rust/app/src/lib.rs").read_text(encoding="utf-8"))


class ChangeTests(unittest.TestCase):
    def test_rollback_after_partial_publication(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            (root / "existing").write_bytes(b"original")
            (root / "old").write_bytes(b"second")
            changes = common.Changes(root)
            changes.update("existing", "changed")
            changes.delete("old")
            changes.create("new", "new data")
            install = common._replace

            def fail_once(path, *args, **kwargs):
                if path.name == "new":
                    raise OSError("disk limit")
                install(path, *args, **kwargs)

            with patch.object(common, "_replace", fail_once), contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaisesRegex(OSError, "disk limit"):
                    changes.apply()
            self.assertEqual({f.name: f.read_bytes() for f in root.iterdir()},
                             {"existing": b"original", "old": b"second"})

    def test_interrupt_and_recovery_never_replace_a_concurrent_edit(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            target = root / "file"
            target.write_bytes(b"original")
            changes = common.Changes(root)
            changes.update("file", "installed")
            changes.create("second", "new")
            install = common._replace

            def interrupt(path, *args, **kwargs):
                if path.name == "second":
                    target.write_bytes(b"independent")
                    raise KeyboardInterrupt()
                install(path, *args, **kwargs)

            with patch.object(common, "_replace", interrupt), contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaisesRegex(common.TemplateError, "independently"):
                    changes.apply()
            self.assertEqual(target.read_bytes(), b"independent")
            self.assertEqual((root / common.JOURNAL / "0.old").read_bytes(), b"original")
            target.write_bytes(b"installed")
            common.recover(root)
            self.assertEqual(target.read_bytes(), b"original")
            self.assertFalse((root / "second").exists())

    def test_unsafe_paths_and_unknown_transaction_directories_are_preserved(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            changes = common.Changes(root)
            for path in ("../escape", ".git/config", "C:/file", root / "absolute"):
                with self.assertRaises(common.TemplateError):
                    changes.create(path, "unexpected")
            transaction = root / common.JOURNAL
            transaction.mkdir()
            (transaction / "personal").touch()
            with self.assertRaises(common.TemplateError):
                common.recover(root)
            self.assertTrue((transaction / "personal").exists())

    @unittest.skipIf(os.name == "nt", "requires Windows developer mode for symlink creation")
    def test_links_and_changed_inputs_abort_before_writing(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            target = root / "file"
            target.write_bytes(b"original")
            (root / "link").symlink_to(target)
            changes = common.Changes(root)
            with self.assertRaises(common.TemplateError):
                changes.update("link", "replacement")
            changes.create("first", "new")
            changes.update("file", "replacement")
            target.write_bytes(b"newer")
            with self.assertRaises(common.TemplateError):
                changes.apply()
            self.assertFalse((root / "first").exists())
            self.assertEqual(target.read_bytes(), b"newer")
