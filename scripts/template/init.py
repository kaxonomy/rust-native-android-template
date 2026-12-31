"""Initialize a fresh checkout from the native Android template."""

import argparse
import html
import json
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
import unicodedata
from datetime import datetime, timezone
from pathlib import Path

from common import ROOT, Changes, TemplateError, module_name, run_cli, windows_reserved
from demo_files import INDEX, verified_paths

CONFIG = Path("config/template.toml")
APP = Path("rust/app/Cargo.toml")
BRIDGE = Path("rust/bridge/Cargo.toml")
LOCK = Path("Cargo.lock")
KEYWORDS = set("""
abstract as assert boolean break byte case catch char class const continue default do double else
enum extends false final finally float for fun goto if implements import in instanceof int interface
is long native new null object package private protected public return short static strictfp super
switch synchronized this throw throws transient true try typealias typeof val var void volatile when while
""".split())
RESERVED_PACKAGES = ("android", "java", "javax", "kotlin", "androidx", "dev.rustnative.renderer",
                     "dev.rustnative.platform", "dev.rustnative.macrobenchmark")


def label(value: str, field: str) -> str:
    value = unicodedata.normalize("NFC", value.strip())
    if (not value or len(value) > 80 or any(unicodedata.category(c) in {"Cc", "Cs", "Zl", "Zp"}
                                              or c in "\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069"
                                              for c in value)):
        raise TemplateError(f"Provide a single-line {field} between 1 and 80 characters.")
    return value


def package_id(value: str) -> str:
    parts = value.split(".")
    if (not 2 <= len(parts) <= 12 or len(value) > 150
            or any(value == p or value.startswith(p + ".") for p in RESERVED_PACKAGES)
            or any(not re.fullmatch("[a-z][a-z0-9_]*", part) or part in KEYWORDS
                   or windows_reserved(part) for part in parts)):
        raise TemplateError("Use a unique Android package with lowercase, non-reserved identifiers.")
    return value


def project_name(name: str, package: str, explicit: str | None) -> str:
    if explicit is not None:
        project = explicit
    else:
        ascii_name = unicodedata.normalize("NFKD", name).encode("ascii", "ignore").decode()
        project = re.sub("[^a-z0-9]+", "-", ascii_name.lower()).strip("-")
        if not re.fullmatch("[a-z][a-z0-9-]{0,47}", project):
            project = package.split(".")[-1].replace("_", "-")
    if not re.fullmatch("[a-z][a-z0-9]*(?:-[a-z0-9]+)*", project):
        raise TemplateError("Use lowercase words separated by hyphens for --project.")
    try:
        module_name(project.replace("-", "_"))
    except TemplateError as error:
        raise TemplateError("Choose a non-reserved --project slug of at most 48 characters.") from error
    return project


def replace_once(source: str, old: str, new: str) -> str:
    if source.count(old) != 1:
        raise TemplateError(f"Expected one matching template declaration for {old.splitlines()[0]}.")
    return source.replace(old, new, 1)


def set_value(source: str, key: str, before, after) -> str:
    def line(value):
        return f"{key} = {json.dumps(value, ensure_ascii=False)}"
    return replace_once(source, line(before), line(after))


def rename_sources(changes: Changes, old: str, new: str, removed: set[Path]) -> None:
    for tree in ("main", "androidTest", "test"):
        base = Path("android/app/src") / tree / "kotlin"
        origin = base.joinpath(*old.split("."))
        target = base.joinpath(*new.split("."))
        for path in sorted((ROOT / origin).rglob("*.kt")):
            key = path.relative_to(ROOT)
            if key in removed:
                continue
            source = changes.read(key)
            if not re.search(rf"(?m)^package {re.escape(old)}(?:\.|\s|$)", source):
                raise TemplateError(f"Unexpected package in {key}.")
            source = re.sub(rf"(?m)^((?:package|import) ){re.escape(old)}(?=\.|\s|$)", rf"\g<1>{new}", source)
            destination = target / key.relative_to(origin)
            if key == destination:
                changes.update(key, source)
            else:
                changes.create(destination, source)
                changes.delete(key)
        if tree == "main":
            changes.read(origin / "MainActivity.kt")


def lockfile(changes: Changes, app: str, bridge: str, old: str, project: str) -> bytes:
    """Have Cargo regenerate only the workspace entries, before changing any project file."""
    previous = changes.read_bytes(LOCK)
    packages = tomllib.loads(previous.decode())["package"]
    if project != old and any(package["name"] == project for package in packages):
        raise TemplateError("The project name conflicts with a locked crate. Set --project explicitly.")
    cargo = shutil.which("cargo")
    if not cargo:
        raise TemplateError("Install Rust with rustup so Cargo can update the workspace lock.")
    with tempfile.TemporaryDirectory(prefix="native-init-") as directory:
        temp = Path(directory)
        (temp / LOCK).write_bytes(previous)
        for path in ("Cargo.toml", "rust-toolchain.toml"):
            (temp / path).write_bytes(changes.read_bytes(path))
        for member in tomllib.loads(changes.read("Cargo.toml"))["workspace"]["members"]:
            manifest = Path(member) / "Cargo.toml"
            original = changes.read(manifest)
            (temp / member / "src").mkdir(parents=True)
            (temp / member / "src/lib.rs").touch()
            for bench in tomllib.loads(original).get("bench", []):
                # Cargo discovers explicit bench targets while reconciling the lock.
                bench_name = module_name(bench["name"])
                benches = temp / member / "benches"
                benches.mkdir(exist_ok=True)
                (benches / f"{bench_name}.rs").touch()
            (temp / manifest).write_text({APP: app, BRIDGE: bridge}.get(manifest, original), encoding="utf-8")
        cmd = [cargo, "update", "--workspace"]
        try:
            result = subprocess.run([*cmd, "--offline"], cwd=temp, timeout=90,
                                    capture_output=True, check=False)
            if result.returncode:
                subprocess.run(cmd, cwd=temp, timeout=180, check=True)
        except subprocess.SubprocessError as error:
            raise TemplateError("Cargo could not resolve the workspace. Check the toolchain and index.") from error
        updated = (temp / LOCK).read_bytes()
    def external(entries):
        return [p for p in entries if "source" in p]
    if external(packages) != external(tomllib.loads(updated.decode())["package"]):
        raise TemplateError("Unexpected external dependency changes. Reconcile the Cargo lock first.")
    return updated


def remove_demo(changes: Changes) -> set[Path]:
    removed = verified_paths(changes)
    entry = Path("rust/app/src/lib.rs")
    source = changes.read(entry)
    block = (
        '#[cfg(feature = "demo")]\n'
        "mod demo;\n"
        '#[cfg(not(feature = "demo"))]\n'
        "mod starter;\n"
        '#[cfg(feature = "demo")]\n'
        "use demo as content;\n"
        '#[cfg(not(feature = "demo"))]\n'
        "use starter as content;\n"
    )
    source, matches = re.subn(
        "^" + re.escape(block), '#[path = "starter.rs"]\nmod content;\n', source, flags=re.MULTILINE
    )
    if matches != 1:
        raise TemplateError("App composition changed. Keep the demo and remove its routes manually.")
    changes.update(entry, source)
    for path in sorted(removed):
        changes.delete(path)
    changes.delete(INDEX)
    return removed


def update_docs(changes: Changes, name: str, author: str, package: str, project: str):
    def safe(value: str):
        return re.sub(r"([\\`*_\[\](){}#!|~])", r"\\\1", html.escape(value, quote=False))
    header = f"# {safe(name)}\n\nAndroid application by {safe(author)}.\n\n"
    header += f"Application ID `{package}` · Rust package `{project}`\n\n"
    readme = Path("README.md")
    if (ROOT / readme).exists():
        source = changes.read(readme)
        marker = "<!-- application-guide -->"
        if source.count(marker) != 1:
            raise TemplateError("Expected the application guide marker in README.md.")
        changes.update(readme, header + source.split(marker)[1].lstrip())
    else:
        changes.create(readme, header + "Run `python scripts/dev.py check` to verify your setup.\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--name", help="Display name, e.g. My App")
    parser.add_argument("--package", help="Unique application ID, e.g. com.example.myapp")
    parser.add_argument("--author", help="Person or organization maintaining the app")
    parser.add_argument("--project", help="Cargo and Gradle project slug, derived from the display name by default")
    parser.add_argument("--preset", choices=("minimal", "standard", "full"))
    parser.add_argument("--remove-demo", action="store_true", help="Replace the demo with a blank Rust starter")
    parser.add_argument("--dry-run", action="store_true", help="Validate and print planned changes")
    args = parser.parse_args()
    changes = Changes()
    text = changes.read(CONFIG)
    config = tomllib.loads(text)
    if config["template"]["initialized"]:
        raise TemplateError("This application has already been initialized.")
    def option(key):
        value = getattr(args, key)
        if value is None:
            if not sys.stdin.isatty():
                parser.error("supply --name, --package and --author for non-interactive use")
            value = input(f"{key.capitalize()}: ")
        return label(value, key)
    name, author, package = option("name"), option("author"), package_id(option("package"))
    project = project_name(name, package, args.project)
    if package == config["package"] or project == config["project"]:
        raise TemplateError("Choose a new package and project name for this app.")
    preset = args.preset or config["preset"]
    demo = config["demo"] and not args.remove_demo
    for key, value in dict(name=name, package=package, author=author, project=project, preset=preset, demo=demo).items():
        text = set_value(text, key, config[key], value)
    text = set_value(text, "initialized", "", datetime.now(timezone.utc).date().isoformat())
    changes.update(CONFIG, text)
    old = config["project"]
    app = set_value(changes.read(APP), "name", old, project)
    bridge = replace_once(changes.read(BRIDGE), f'package = "{old}"', f'package = "{project}"')
    removed = remove_demo(changes) if not demo else set()
    if not demo:
        app = replace_once(app, 'demo = ["dep:native-state"]\n', "")
        app = replace_once(app, 'native-state = { path = "../state", optional = true }\n', "")
        bridge = replace_once(bridge, 'demo = ["application/demo"]\n', "")
    features = tomllib.loads(changes.read("config/defaults.toml"))["profiles"][preset]
    enabled = [m for m in ("storage", "network") if config["modules"].get(m, m in features)]
    if demo:
        enabled.append("demo")
    app = replace_once(app, 'default = ["storage", "demo"]', f"default = {json.dumps(enabled)}")
    bridge_features = ["minimal", *enabled]
    bridge = replace_once(bridge, 'default = ["standard", "demo"]', f"default = {json.dumps(bridge_features)}")
    changes.update(APP, app)
    changes.update(BRIDGE, bridge)
    rename_sources(changes, config["package"], package, removed)
    update_docs(changes, name, author, package, project)
    changes.update(LOCK, lockfile(changes, app, bridge, old, project))
    changes.apply(dry_run=args.dry_run)
    if not args.dry_run:
        print(f"Initialized {name} ({package}). Run python scripts/dev.py check.")


if __name__ == "__main__":
    run_cli(main)
