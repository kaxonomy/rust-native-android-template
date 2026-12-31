"""Make disposable clean source copies without build products or local credentials."""

import shutil
import tempfile
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXCLUDED = shutil.ignore_patterns(
    ".git", ".gradle", ".kotlin", ".idea", ".cxx", "target", "build", "__pycache__",
    "local.properties", "*.jks", "*.keystore", "*.p12", "*.pem", ".env*", "*.pyc", "*.iml",
    ".template-transaction", "artifacts",
)


def copy_sources(destination: Path, root: Path = ROOT) -> None:
    def ignore(directory, entries):
        ignored = EXCLUDED(directory, entries)
        if Path(directory) == root / "scripts":
            ignored.discard("build")
        return ignored | {item for item in entries if (Path(directory) / item).is_symlink()}

    if destination.resolve().is_relative_to(root.resolve()):
        raise ValueError("Use a temporary directory outside the source tree.")
    shutil.copytree(root, destination, ignore=ignore)


@contextmanager
def project_copy():
    with tempfile.TemporaryDirectory(prefix="Native Kit Ω ") as workspace:
        path = Path(workspace) / "app with spaces"
        copy_sources(path)
        yield path


@contextmanager
def generator_copy():
    """Isolate generator tests from the app's existing feature names and edits."""
    with tempfile.TemporaryDirectory(prefix="Generator Ω ") as workspace:
        project = Path(workspace)
        scripts = Path("scripts/template")
        shutil.copytree(ROOT / scripts, project / scripts, ignore=EXCLUDED)
        app = Path("rust/app/src")
        components = project / app / "components"
        components.mkdir(parents=True)
        shutil.copyfile(ROOT / app / "lib.rs", project / app / "lib.rs")
        (components / "mod.rs").write_text("pub mod heading;\n", encoding="utf-8", newline="\n")
        (components / "heading.rs").touch()
        registry = app / "features/mod.rs"
        original = (ROOT / registry).read_text(encoding="utf-8")
        (project / registry).parent.mkdir(parents=True)
        preamble, marker, _ = original.partition("// Generated feature modules\n")
        if not marker:
            raise ValueError("Missing feature registry marker")
        (project / registry).write_text(
            preamble + marker + "\nregister_features! {}\n", encoding="utf-8", newline="\n"
        )
        yield project
