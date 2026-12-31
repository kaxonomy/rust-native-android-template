"""Preview or apply a framework upgrade from two trusted local template commits."""

import argparse
import os
import re
import subprocess
import tomllib
from dataclasses import dataclass
from pathlib import Path, PurePosixPath

from common import JOURNAL, ROOT, Changes, TemplateError, run_cli, windows_reserved

CONFIG = "config/template.toml"
PORTABLE = (
    "android/platform/src/", "android/renderer/src/", "rust/bridge/src/", "rust/bridge/tests/",
    "rust/design-system/src/", "rust/network/src/", "rust/platform/src/", "rust/state/src/",
    "rust/storage/src/", "rust/ui/src/", "tests/fixtures/",
)
BOUNDARIES = {
    "android/renderer/src/main/kotlin/dev/rustnative/renderer/NativeBridge.kt",
    "android/renderer/src/main/kotlin/dev/rustnative/renderer/Wire.kt",
    "docs/architecture/protocol.md",
    "rust/app/Cargo.toml", "rust/app/src/lib.rs", "rust/app/src/persistence.rs",
    "rust/bridge/src/lib.rs", "rust/bridge/src/protocol.rs", "rust/design-system/src/lib.rs",
    "rust/platform/src/lib.rs", "rust/storage/src/schema.rs", "rust/ui/src/lib.rs",
}
APP_CONTENT = ("android/app/src/androidTest/", "android/app/src/main/res/", "android/app/src/test/",
               "rust/app/")
TEMPLATE_CONTENT = (".github/", "docs/", "scripts/template/", "tests/")
TEMPLATE_FILES = {".editorconfig", ".gitignore", "AGENTS.md", "CHANGELOG.md", "IMPLEMENTATION.md", "README.md"}
VERSION = re.compile(r"[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}")
TABLE = re.compile(r"(?m)^[ \t]*\[template\][ \t]*(?:#[^\r\n]*)?\r?\n(.*?)(?=^[ \t]*\[|\Z)", re.S)
FRAMEWORK = re.compile(r"(?m)^[ \t]*framework[ \t]*=[ \t]*([\"'])([^\r\n]*?)\1[ \t]*(?:#[^\r\n]*)?\r?$")


@dataclass(frozen=True)
class Delta:
    path: str
    old_mode: bytes
    new_mode: bytes
    old_blob: str
    new_blob: str

    def regular(self) -> bool:
        return {self.old_mode, self.new_mode} <= {b"000000", b"100644"}


def git(repo: Path, *args: str) -> bytes:
    # Ignore inherited Git repository overrides and prohibit lazy fetching in a partial clone.
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(GIT_NO_LAZY_FETCH="1", GIT_NO_REPLACE_OBJECTS="1", GIT_ALLOW_PROTOCOL="", GIT_TERMINAL_PROMPT="0")
    try:
        result = subprocess.run(["git", *args], cwd=repo, env=env, capture_output=True, timeout=30, check=False)
    except subprocess.TimeoutExpired as error:
        raise TemplateError(f"Git {args[0]} timed out in the upstream checkout.") from error
    if result.returncode:
        detail = result.stderr.decode(errors="replace").strip()
        raise TemplateError(f"Git {args[0]} failed in the upstream checkout. {detail}")
    return result.stdout


def path_name(raw: bytes) -> str:
    relative = raw.decode("utf-8")
    path = PurePosixPath(relative)
    if (path.is_absolute() or not path.parts or path.as_posix() != relative
            or re.search(r"[\\:\x00-\x1f\x7f]", relative)
            or any(part == ".." or part.casefold() in {".git", JOURNAL}
                   or part.endswith((".", " ")) or windows_reserved(part.partition(".")[0]) for part in path.parts)):
        raise TemplateError(f"Unsafe upstream path {relative!r}.")
    return relative


def deltas(repo: Path, old: str, new: str) -> dict[str, Delta]:
    data = git(repo, "diff-tree", "-r", "--no-commit-id", "--raw", "-z", "--no-abbrev", "--no-renames",
               "--no-ext-diff", "--ignore-submodules=none", old, new, "--")
    fields = data.split(b"\0")
    if fields.pop() or len(fields) % 2:
        raise TemplateError("Unexpected upstream Git diff format.")
    changes = {}
    for header, filename in zip(fields[::2], fields[1::2], strict=True):
        old_mode, new_mode, old_blob, new_blob, _ = header.removeprefix(b":").split()
        relative = path_name(filename)
        changes[relative] = Delta(relative, old_mode, new_mode, old_blob.decode("ascii"), new_blob.decode("ascii"))
    return changes


def config(source: bytes) -> dict:
    values = tomllib.loads(source.decode("utf-8"))
    table = values.get("template")
    if (not isinstance(table, dict)
            or any(not isinstance(table.get(key), str) or not VERSION.fullmatch(table[key])
                   for key in ("original", "framework"))
            or not isinstance(table.get("initialized"), str)):
        raise TemplateError(f"Invalid version lineage in {CONFIG}.")
    return values


def shape(values: dict) -> dict:
    """Recognize changes to the manifest contract while keeping local values."""
    return {key: shape(value) if isinstance(value, dict) else type(value) for key, value in values.items()}


def set_framework(source: bytes, values: dict, version: str) -> bytes:
    text = source.decode("utf-8")
    tables = list(TABLE.finditer(text))
    lines = list(FRAMEWORK.finditer(tables[0][1])) if len(tables) == 1 else []
    if len(lines) != 1 or lines[0][2] != values["template"]["framework"]:
        raise TemplateError(f"Expected a single-line framework assignment in [template] in {CONFIG}.")
    start, end = (tables[0].start(1) + offset for offset in lines[0].span(2))
    updated = (text[:start] + version + text[end:]).encode("utf-8")
    values["template"]["framework"] = version
    if config(updated) != values:
        raise TemplateError(f"Could not update framework metadata safely in {CONFIG}.")
    return updated


def classify(delta: Delta) -> str:
    path = delta.path
    if path in BOUNDARIES or path.endswith(("/AndroidManifest.xml", "/Cargo.toml")):
        return "manual"
    if path.startswith(PORTABLE):
        return "portable" if delta.regular() else "manual"
    if path.startswith(APP_CONTENT + TEMPLATE_CONTENT) or path in TEMPLATE_FILES or path.endswith("/AGENTS.md"):
        return "preserved"
    return "manual"


def blob(repo: Path, name: str) -> bytes:
    return git(repo, "cat-file", "blob", name)


def stage(changes: Changes, repo: Path, delta: Delta) -> None:
    path = delta.path
    if delta.old_mode == b"000000":
        changes.create(path, blob(repo, delta.new_blob))
        return
    current = changes.read_bytes(path)
    executable = os.name != "nt" and bool((changes.root / path).stat().st_mode & 0o100)
    if current != blob(repo, delta.old_blob) or executable:
        raise TemplateError(f"Local change at {path}. Merge this path manually.")
    if delta.new_mode == b"000000":
        changes.delete(path)
    else:
        changes.update(path, blob(repo, delta.new_blob))


def upgrade(app: Path, repo: Path, base: str, target: str, apply: bool) -> None:
    changes = Changes(app)
    repo = repo.resolve(strict=True)
    if changes.root == repo or git(repo, "rev-parse", "--show-prefix").strip():
        raise TemplateError("Use a separate local upstream checkout and provide its root directory.")
    old = git(repo, "rev-parse", "--verify", "--end-of-options", f"{base}^{{commit}}").decode("ascii").strip()
    new = git(repo, "rev-parse", "--verify", "--end-of-options", f"{target}^{{commit}}").decode("ascii").strip()
    if old == new:
        raise TemplateError("Provide two distinct upstream commits.")
    if git(repo, "merge-base", old, new).strip() != old.encode("ascii"):
        raise TemplateError("The old upstream commit must be an ancestor of the new commit.")

    entries = deltas(repo, old, new)
    manifest = entries.pop(CONFIG, None)
    if not manifest or (manifest.old_mode, manifest.new_mode) != (b"100644", b"100644"):
        raise TemplateError(f"Both upstream commits must have a regular {CONFIG} and a framework version change.")
    upstream_old = config(blob(repo, manifest.old_blob))
    upstream_new = config(blob(repo, manifest.new_blob))
    if upstream_old["template"]["initialized"] or upstream_new["template"]["initialized"]:
        raise TemplateError("Use source template commits for --from and --to.")
    before = upstream_old["template"]["framework"]
    after = upstream_new["template"]["framework"]
    if before == after:
        raise TemplateError("The upstream framework version must change between the commits.")

    local_source = changes.read_bytes(CONFIG)
    local_config = config(local_source)
    if not local_config["template"]["initialized"]:
        raise TemplateError("The application must already be initialized.")
    if local_config["template"]["framework"] != before:
        raise TemplateError(f"The app records framework {local_config['template']['framework']} but --from records {before}.")
    print(f"Framework {before} ({old}) -> {after} ({new})")
    if shape(upstream_old) != shape(upstream_new):
        print(f"manual    {CONFIG} (upstream manifest schema changed)")
        manual = True
    else:
        manual = False
    portable = []
    for delta in entries.values():
        scope = classify(delta)
        if scope == "portable":
            portable.append(delta)
        else:
            print(f"{scope:9} {delta.path}")
            manual |= scope == "manual"
    if manual:
        for delta in portable:
            print(f"candidate {delta.path}")
        raise TemplateError("This range requires manual integration. No files were changed.")

    for delta in portable:
        stage(changes, repo, delta)
    changes.update(CONFIG, set_framework(local_source, local_config, after))
    changes.apply(dry_run=not apply)
    if not apply:
        print("Preview only. Review the listed changes before running with --apply.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--app", type=Path, default=ROOT, help="generated app root (default is this checkout)")
    parser.add_argument("--upstream", type=Path, required=True, help="root of the trusted local template checkout")
    parser.add_argument("--from", dest="base", required=True, help="upstream commit matching the app's current framework")
    parser.add_argument("--to", dest="target", required=True, help="newer upstream commit")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--dry-run", action="store_true", help="preview without writing (default)")
    mode.add_argument("--apply", action="store_true", help="apply the previewed upgrade and update the framework version")
    args = parser.parse_args()
    upgrade(args.app, args.upstream, args.base, args.target, args.apply)


if __name__ == "__main__":
    run_cli(main)
