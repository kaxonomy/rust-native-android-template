import subprocess
import sys
import unittest

from tests.project_copy import generator_copy


COMPONENTS = "rust/app/src/components"
EXAMPLES = "docs/examples/components"


def run_generator(root, *args):
    return subprocess.run(
        [sys.executable, "scripts/template/add_component.py", *args],
        cwd=root,
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=30,
    )


class ComponentGeneratorTests(unittest.TestCase):
    def test_previews_and_generates_module_registration_and_example(self):
        with generator_copy() as root:
            registry = root / COMPONENTS / "mod.rs"
            source = root / COMPONENTS / "task_card.rs"
            example = root / EXAMPLES / "task_card.md"
            before = registry.read_bytes()

            preview = run_generator(root, "task_card", "--dry-run")
            self.assertEqual(preview.returncode, 0, preview.stderr)
            for file in (registry, source, example):
                self.assertIn(file.relative_to(root).as_posix(), preview.stdout)
            self.assertEqual(registry.read_bytes(), before)
            self.assertFalse(source.exists())
            self.assertFalse(example.exists())

            generated = run_generator(root, "task_card")
            self.assertEqual(generated.returncode, 0, generated.stderr)
            self.assertEqual(registry.read_bytes(), before + b"\npub mod task_card;\n")
            self.assertIn("pub fn view(ids: Ids, content: Content<'_>) -> Node", source.read_text("utf-8"))
            documentation = example.read_text("utf-8")
            self.assertIn("components::task_card::{Content, Ids, view}", documentation)
            self.assertIn("Event::Tap", documentation)

            original_source = source.read_bytes()
            original_example = example.read_bytes()
            duplicate = run_generator(root, "task_card")
            self.assertNotEqual(duplicate.returncode, 0)
            self.assertIn("already exists", duplicate.stderr)
            self.assertEqual(registry.read_bytes(), before + b"\npub mod task_card;\n")
            self.assertEqual(source.read_bytes(), original_source)
            self.assertEqual(example.read_bytes(), original_example)

    def test_crlf_registry_is_preserved_in_preview_and_normalized_on_generation(self):
        with generator_copy() as root:
            registry = root / COMPONENTS / "mod.rs"
            before = b"// Existing components.\r\npub mod heading;\r\n"
            registry.write_bytes(before)

            preview = run_generator(root, "status_card", "--dry-run")
            self.assertEqual(preview.returncode, 0, preview.stderr)
            self.assertEqual(registry.read_bytes(), before)

            generated = run_generator(root, "status_card")
            self.assertEqual(generated.returncode, 0, generated.stderr)
            self.assertEqual(
                registry.read_bytes(), b"// Existing components.\npub mod heading;\n\npub mod status_card;\n"
            )

    def test_rejects_invalid_and_reserved_names(self):
        with generator_copy() as root:
            registry = root / COMPONENTS / "mod.rs"
            before = registry.read_bytes()
            for name in ("../outside", "some-card", "MixedCase", "type", "con", "foo__bar"):
                with self.subTest(name=name):
                    result = run_generator(root, name)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("lower_snake_case", result.stderr)
            self.assertEqual(registry.read_bytes(), before)

    def test_refuses_existing_module_directory_and_registration(self):
        with generator_copy() as root:
            modules = root / COMPONENTS
            registry = modules / "mod.rs"
            before = registry.read_bytes() + b'\n#[path = "different.rs"]\npub(crate) mod registered;\n'
            registry.write_bytes(before)
            module = modules / "existing" / "mod.rs"
            module.parent.mkdir()
            module.write_bytes(b"// Custom component.\n")

            for name, error in (("existing", "already exists"), ("registered", "already registered")):
                with self.subTest(name=name):
                    result = run_generator(root, name, "--dry-run")
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(error, result.stderr)
                    self.assertFalse((modules / f"{name}.rs").exists())
                    self.assertFalse((root / EXAMPLES / f"{name}.md").exists())
            self.assertEqual(registry.read_bytes(), before)
            self.assertEqual(module.read_bytes(), b"// Custom component.\n")

    def test_document_collision_leaves_module_and_registration_untouched(self):
        with generator_copy() as root:
            registry = root / COMPONENTS / "mod.rs"
            before = registry.read_bytes()
            example = root / EXAMPLES / "task_card.md"
            example.parent.mkdir(parents=True, exist_ok=True)
            example.write_bytes(b"# Existing documentation\n")

            result = run_generator(root, "task_card")
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("already exists", result.stderr)
            self.assertFalse((root / COMPONENTS / "task_card.rs").exists())
            self.assertEqual(registry.read_bytes(), before)
            self.assertEqual(example.read_bytes(), b"# Existing documentation\n")


if __name__ == "__main__":
    unittest.main()
