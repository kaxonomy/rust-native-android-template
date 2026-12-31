"""Shared path checks and recoverable file changes for local template commands."""

import json
import os
import re
import shutil
import stat
import sys
from collections.abc import Callable
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JOURNAL = ".template-transaction"
OWNER = b"native-android-template transaction v1\n"
RESERVED = set("""
_ Self abstract as async await become box break const continue crate do dyn else enum
extern false final fn for gen if impl in let loop macro match mod move mut override priv pub
ref return self static struct super trait true try type typeof union unsafe unsized use
virtual where while yield macro_rules safe raw
""".split())


class TemplateError(Exception):
    """Expected configuration or precondition failure."""


def module_name(value: str) -> str:
    if (
        len(value) > 48 or not re.fullmatch(r"[a-z][a-z0-9]*(?:_[a-z0-9]+)*", value)
        or value in RESERVED or windows_reserved(value)
    ):
        raise TemplateError("Use a short, non-reserved lower_snake_case module name.")
    return value


def windows_reserved(value: str) -> bool:
    return bool(re.fullmatch(r"con|prn|aux|nul|com[1-9]|lpt[1-9]", value, re.IGNORECASE))


def run_cli(main: Callable[[], None]) -> None:
    try:
        main()
    except (TemplateError, OSError, ValueError) as error:
        sys.exit(f"Template command failed. {error}")


def _path(root: Path, relative: str | Path) -> Path:
    key = Path(relative)
    if (not key.parts or key.anchor or ".." in key.parts or "\\" in key.as_posix()
            or ":" in key.as_posix() or key.parts[0].casefold() in {".git", JOURNAL}):
        raise TemplateError(f"Unsafe path {relative}.")
    current = root
    for part in key.parts:
        current /= part
        if current.is_symlink() or (hasattr(current, "is_junction") and current.is_junction()):
            raise TemplateError(f"Refusing to follow a link at {key}.")
    return current


def _current(path: Path) -> bytes | None:
    try:
        info = path.stat()
    except FileNotFoundError:
        return None
    if not stat.S_ISREG(info.st_mode):
        raise TemplateError(f"Expected a regular file at {path.name}.")
    return path.read_bytes()


def _replace(path: Path, source: Path, *, create: bool) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if create:
        # A hard link installs the staged file atomically without replacing a concurrent creation.
        os.link(source, path)
    else:
        os.replace(source, path)


class Changes:
    """Preflight the whole plan, stage originals and roll back a failed change."""

    def __init__(self, root: Path = ROOT):
        self.root = root.resolve(strict=True)
        self.before: dict[Path, bytes | None] = {}
        self.after: dict[Path, bytes | None] = {}

    def _record(self, relative: str | Path) -> Path:
        path = _path(self.root, relative)
        if path not in self.before:
            self.before[path] = _current(path)
        return path

    def read_bytes(self, path: str | Path) -> bytes:
        value = self.before[self._record(path)]
        if value is None:
            raise TemplateError(f"Missing {path}.")
        return value

    def read(self, path: str | Path) -> str:
        return self.read_bytes(path).decode("utf-8").replace("\r\n", "\n")

    def _plan(self, relative, content, *, create: bool):
        path = self._record(relative)
        if path in self.after:
            raise TemplateError(f"Duplicate change for {relative}.")
        if create and self.before[path] is not None:
            raise TemplateError(f"{relative} already exists.")
        if not create and self.before[path] is None:
            raise TemplateError(f"Missing {relative}.")
        data = content.encode("utf-8") if isinstance(content, str) else content
        if self.before[path] != data:
            self.after[path] = data

    def create(self, path, content):
        self._plan(path, content, create=True)

    def update(self, path, content):
        self._plan(path, content, create=False)

    def delete(self, path):
        self._plan(path, None, create=False)

    def _verify(self, path: Path):
        key = path.relative_to(self.root)
        if _current(_path(self.root, key)) != self.before[path]:
            raise TemplateError(f"{key} changed during preparation. Run the command again.")

    def apply(self, dry_run: bool = False) -> None:
        folder = self.root / JOURNAL
        if folder.exists() or folder.is_symlink():
            raise TemplateError("Another command is active or was interrupted. See scripts/template/recover.py.")
        for path in self.before:
            self._verify(path)
        for path, content in self.after.items():
            action = "delete" if content is None else "create" if self.before[path] is None else "update"
            print(f"{action:6} {path.relative_to(self.root).as_posix()}")
        if dry_run or not self.after:
            return
        folder.mkdir(mode=0o700)
        (folder / "owner").write_bytes(OWNER)
        try:
            records = []
            for i, (path, data) in enumerate(self.after.items()):
                old = self.before[path]
                if old is not None:
                    shutil.copy2(path, folder / f"{i}.old")
                    if (folder / f"{i}.old").read_bytes() != old:
                        raise TemplateError(f"{path.name} changed while staging.")
                if data is not None:
                    staged = folder / f"{i}.new"
                    staged.write_bytes(data)
                    if old is not None:
                        shutil.copymode(path, staged)
                records.append([path.relative_to(self.root).as_posix(), old is not None, data is not None])
            plan = folder / "plan.json"
            plan.write_text(json.dumps(records), encoding="utf-8")
            (folder / "ready").touch()
            for i, (path, data) in enumerate(self.after.items()):
                self._verify(path)
                if data is None:
                    path.unlink()
                else:
                    prepared = folder / "install"
                    shutil.copy2(folder / f"{i}.new", prepared)
                    _replace(path, prepared, create=self.before[path] is None)
                    prepared.unlink(missing_ok=True)
            (folder / "complete").touch()
        except BaseException as primary:
            try:
                recover(self.root)
            except (OSError, TemplateError, ValueError) as cleanup:
                raise TemplateError(f"{primary} Rollback needs attention. {cleanup}") from primary
            raise
        shutil.rmtree(folder)


def recover(root: Path = ROOT) -> None:
    """Undo interrupted installs. Keep the originals when a file was independently edited."""
    folder = root / JOURNAL
    if (folder.is_symlink() or not folder.is_dir()
            or (hasattr(folder, "is_junction") and folder.is_junction())
            or _current(folder / "owner") != OWNER):
        raise TemplateError("No template transaction directory found.")
    for entry in folder.iterdir():
        if (entry.is_symlink() or not entry.is_file()
                or not re.fullmatch(r"owner|ready|complete|plan\.json|install|restore|\d+\.(?:old|new)", entry.name)):
            raise TemplateError(f"Unexpected entry in {JOURNAL}. Preserve it before recovery.")
    if (folder / "ready").is_file() and not (folder / "complete").is_file():
        records = json.loads((folder / "plan.json").read_text(encoding="utf-8"))
        for i, (relative, existed, written) in reversed(list(enumerate(records))):
            path = _path(root, relative)
            old = folder / f"{i}.old"
            previous = old.read_bytes() if existed else None
            installed = (folder / f"{i}.new").read_bytes() if written else None
            current = _current(path)
            if current == previous:
                continue
            if current != installed:
                raise TemplateError(f"{relative} changed independently. Originals kept under {JOURNAL}.")
            if previous is None:
                path.unlink()
            else:
                prepared = folder / "restore"
                shutil.copy2(old, prepared)
                _replace(path, prepared, create=current is None)
                prepared.unlink(missing_ok=True)
    shutil.rmtree(folder)
