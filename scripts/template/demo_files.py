"""Record the demo files eligible for removal from a fresh checkout."""

import argparse
import hashlib
import json
from pathlib import Path

from common import ROOT, Changes, TemplateError, run_cli

INDEX = Path("scripts/template/demo-files.json")
PATTERNS = (
    "rust/app/src/demo/**/*",
    "android/app/src/androidTest/kotlin/**/NativeAppTest.kt",
    "android/macrobenchmark/src/main/kotlin/**/PerformanceListBenchmark.kt",
    "docs/demo/**/*",
)


def digest(path: Path, data: bytes) -> str:
    if path.suffix in {".kt", ".rs", ".json", ".md"}:
        data = data.replace(b"\r\n", b"\n")
    return hashlib.sha256(data).hexdigest()


def verified_paths(changes: Changes) -> set[Path]:
    records = json.loads(changes.read(INDEX))
    if not isinstance(records, dict) or "rust/app/src/demo/mod.rs" not in records:
        raise TemplateError("Expected a complete demo removal index.")
    # An index edit must never authorize deletion of unrelated application files.
    candidates = {
        path.relative_to(changes.root).as_posix()
        for pattern in PATTERNS
        for path in changes.root.glob(pattern)
        if path.is_file()
    }
    paths = set()
    for name, expected in records.items():
        if name not in candidates:
            raise TemplateError(f"Missing or unexpected demo source {name}.")
        path = Path(name)
        if digest(path, changes.read_bytes(path)) != expected:
            raise TemplateError(f"Demo source {path} was modified. Keep or move your edits before removal.")
        paths.add(path)
    return paths


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Refresh the index as a template maintainer")
    args = parser.parse_args()
    changes = Changes()
    records = {}
    for pattern in PATTERNS:
        for path in ROOT.glob(pattern):
            if path.is_file():
                relative = path.relative_to(ROOT)
                records[relative.as_posix()] = digest(relative, changes.read_bytes(relative))
    if "rust/app/src/demo/mod.rs" not in records:
        raise TemplateError("Refresh this list only in the original template with the demo present.")
    content = json.dumps(records, sort_keys=True, indent=2) + "\n"
    if args.write:
        if (ROOT / INDEX).exists():
            changes.update(INDEX, content)
        else:
            changes.create(INDEX, content)
        changes.apply()
    elif changes.read(INDEX).replace("\r\n", "\n") != content:
        raise TemplateError("Demo index differs. Review the changes and run scripts/template/demo_files.py --write.")


if __name__ == "__main__":
    run_cli(main)
