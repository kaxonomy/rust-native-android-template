import subprocess
import sys
import unittest
from pathlib import Path

from tests.project_copy import generator_copy


FEATURES = Path("rust/app/src/features")
REGISTRY = FEATURES / "mod.rs"
EXAMPLES = Path("docs/examples/features")
SCRIPT = Path("scripts/template/add_feature.py")


def generate(root, *arguments):
    return subprocess.run(
        [sys.executable, str(SCRIPT), *arguments],
        cwd=root,
        capture_output=True,
        encoding="utf-8",
        check=False,
        timeout=30,
    )


class FeatureGeneratorTests(unittest.TestCase):
    def test_dry_run_previews_the_feature_and_route_without_writing(self):
        with generator_copy() as root:
            before = (root / REGISTRY).read_bytes()
            result = generate(root, "settings", "--dry-run")

            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn((FEATURES / "settings" / "state.rs").as_posix(), result.stdout)
            self.assertIn(REGISTRY.as_posix(), result.stdout)
            self.assertIn((EXAMPLES / "settings.md").as_posix(), result.stdout)
            self.assertEqual((root / REGISTRY).read_bytes(), before)
            self.assertFalse((root / FEATURES / "settings").exists())
            self.assertFalse((root / EXAMPLES / "settings.md").exists())

    def test_settings_can_coexist_with_the_demo_and_keep_its_ids(self):
        with generator_copy() as root:
            app = root / "rust/app/src/lib.rs"
            original_app = app.read_bytes()

            first = generate(root, "settings")
            self.assertEqual(first.returncode, 0, first.stderr)
            second = generate(root, "account_history")
            self.assertEqual(second.returncode, 0, second.stderr)
            third = generate(root, "profile")
            self.assertEqual(third.returncode, 0, third.stderr)

            registry = (root / REGISTRY).read_text(encoding="utf-8")
            self.assertIn("mod account_history;\nmod profile;\nmod settings;", registry)
            self.assertIn(
                "    settings = 100000,\n    account_history = 101000,\n    profile = 102000,",
                registry,
            )
            self.assertEqual(app.read_bytes(), original_app)
            for name in ("settings", "account_history", "profile"):
                with self.subTest(name=name):
                    self.assertEqual(
                        {path.name for path in (root / FEATURES / name).iterdir()},
                        {"mod.rs", "state.rs", "actions.rs", "reducer.rs", "view.rs", "tests.rs"},
                    )
                    self.assertTrue((root / EXAMPLES / f"{name}.md").is_file())

    def test_invalid_names_leave_the_registry_untouched(self):
        with generator_copy() as root:
            before = (root / REGISTRY).read_bytes()
            for name in ("Settings", "../escape", "type", "con", "no__gap", "écran"):
                with self.subTest(name=name):
                    result = generate(root, name)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("lower_snake_case", result.stderr)
                    self.assertEqual((root / REGISTRY).read_bytes(), before)

    def test_duplicate_generation_preserves_edited_feature(self):
        with generator_copy() as root:
            result = generate(root, "profile")
            self.assertEqual(result.returncode, 0, result.stderr)
            source = root / FEATURES / "profile" / "state.rs"
            source.write_text("// A local edit.\n", encoding="utf-8")
            before = (root / REGISTRY).read_bytes()

            duplicate = generate(root, "profile")
            self.assertNotEqual(duplicate.returncode, 0)
            self.assertIn("already exists", duplicate.stderr)
            self.assertEqual(source.read_text(encoding="utf-8"), "// A local edit.\n")
            self.assertEqual((root / REGISTRY).read_bytes(), before)

    def test_existing_unregistered_sources_are_preserved(self):
        with generator_copy() as root:
            before = (root / REGISTRY).read_bytes()
            paths = [root / FEATURES / "already_here", root / FEATURES / "flat_module.rs"]
            paths[0].mkdir()
            paths[1].write_text("// A handwritten module.\n", encoding="utf-8")
            for path in paths:
                with self.subTest(path=path.name):
                    result = generate(root, path.stem)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("already exists", result.stderr)
                    self.assertFalse((root / EXAMPLES / f"{path.stem}.md").exists())
                    self.assertEqual((root / REGISTRY).read_bytes(), before)
            self.assertEqual(list(paths[0].iterdir()), [])
            self.assertEqual(paths[1].read_text(encoding="utf-8"), "// A handwritten module.\n")

    def test_documentation_collision_prevents_all_source_changes(self):
        with generator_copy() as root:
            example = root / EXAMPLES / "profile.md"
            example.parent.mkdir(parents=True, exist_ok=True)
            example.write_text("# Existing profile guide\n", encoding="utf-8")
            before = (root / REGISTRY).read_bytes()

            result = generate(root, "profile")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("already exists", result.stderr)
            self.assertFalse((root / FEATURES / "profile").exists())
            self.assertEqual((root / REGISTRY).read_bytes(), before)
            self.assertEqual(example.read_text(encoding="utf-8"), "# Existing profile guide\n")

    def test_corrupt_registration_is_rejected(self):
        with generator_copy() as root:
            registry = root / REGISTRY
            original = registry.read_text(encoding="utf-8")
            corrupted = original.replace(
                "register_features! {}",
                "register_features! {\n    settings = 100000,\n}",
            )
            self.assertNotEqual(corrupted, original)
            registry.write_text(corrupted, encoding="utf-8")

            result = generate(root, "profile")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("inconsistent", result.stderr)
            self.assertFalse((root / FEATURES / "profile").exists())
            self.assertEqual(registry.read_text(encoding="utf-8"), corrupted)


if __name__ == "__main__":
    unittest.main()
