#!/usr/bin/env python3
"""Generate or verify the offline third-party runtime inventory."""

import argparse
from dataclasses import dataclass
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import tomllib
import xml.etree.ElementTree as ET
import zipfile

if not __package__:
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from scripts import dev


ROOT = dev.ROOT
NOTICES = ROOT / "docs" / "licenses"
ANDROID_TARGETS = ("aarch64-linux-android", "armv7-linux-androideabi", "x86_64-linux-android")
LICENSE_FILE = re.compile(r"(?:licen[cs]e|notice|copying|copyright|unlicense)(?:[-_.].*)?", re.I)
MAVEN_PART = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.+\-]*")
TEXT_LIMIT = 256 * 1024
ARCHIVE_LIMIT = 64 * 1024 * 1024

# Add licenses here after reviewing their terms for use and redistribution.
ALLOWED_LICENSES = frozenset({
    "Apache-2.0", "BSD-3-Clause", "BSL-1.0", "CDLA-Permissive-2.0", "ISC",
    "LicenseRef-SQLite-Public-Domain", "MIT", "MIT-0", "Unicode-3.0", "Unlicense", "Zlib",
})
APACHE_URLS = frozenset({
    "http://www.apache.org/licenses/LICENSE-2.0.txt",
    "https://www.apache.org/licenses/LICENSE-2.0.txt",
    "http://www.apache.org/licenses/LICENSE-2.0",
    "https://www.apache.org/licenses/LICENSE-2.0",
})
APACHE_APPENDIX = re.compile(
    r"(?P<before>APPENDIX: How to apply the Apache License to your work\. "
    r"To apply the Apache License to your work, attach the following boilerplate notice,"
    r".+?\(Don't include the brackets!\).+?third-party archives\.) "
    r"(?P<copyright>Copyright .+?) "
    r"(?P<after>Licensed under the Apache License,.+)",
)
APACHE_SAMPLE_COPYRIGHTS = frozenset({
    "Copyright [yyyy] [name of copyright owner]",
    "Copyright {yyyy} {name of copyright owner}",
})
# The published crates omit these files. Pin supplementary source to the exact release.
RUST_SUPPLEMENTS = {
    ("jni", "0.22.5"): (
        "https://github.com/jni-rs/jni-rs/tree/f396f5a9d21583e62df38d78bb66b705167bdde3",
        "jni-0.22.5-LICENSE-MIT.txt",
    ),
    ("rustls-platform-verifier-android", "0.2.0"): (
        "https://github.com/rustls/rustls-platform-verifier/tree/252e25161a91af476cbea620e29d277592d27ec7",
        "rustls-platform-verifier-android-0.2.0-LICENSE-MIT.txt",
    ),
}
GRADLE_INIT = """
import groovy.json.JsonOutput
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedArtifactResult
import org.gradle.api.artifacts.result.UnresolvedComponentResult
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact

def pomFiles(query) {
    query.withArtifacts(MavenModule, MavenPomArtifact).execute().components.collectEntries { component ->
        if (component instanceof UnresolvedComponentResult) {
            throw component.failure
        }
        def poms = component.getArtifacts(MavenPomArtifact)
        if (poms.size() != 1) {
            throw new GradleException("Expected one Maven POM for ${component.id.displayName}")
        }
        def pom = poms.iterator().next()
        if (pom instanceof UnresolvedArtifactResult) {
            throw pom.failure
        }
        [(component.id): pom.file.absolutePath]
    }
}

gradle.beforeProject { project ->
    if (project.path == ':app') {
        project.tasks.register('printNoticesRuntimeArtifacts') {
            doLast {
                def report = new File(System.getProperty('notices.report'))
                def parent = System.getProperty('notices.parent')
                if (parent != null) {
                    def (group, name, version) = parent.split(':')
                    def query = project.dependencies.createArtifactResolutionQuery().forModule(group, name, version)
                    def rows = pomFiles(query).collect { id, path ->
                        [group: id.group, name: id.module, version: id.version, path: path]
                    }
                    report.setText(JsonOutput.toJson(rows), 'UTF-8')
                    return
                }
                def runtime = project.configurations.getByName('releaseRuntimeClasspath')
                def view = runtime.incoming.artifactView {
                    componentFilter { it instanceof ModuleComponentIdentifier }
                }
                def artifacts = view.artifacts.artifacts
                def poms = [:]
                if (Boolean.getBoolean('notices.resolve')) {
                    // Gradle module metadata and cached binaries can satisfy runtime resolution without POMs.
                    def ids = artifacts.collect { it.id.componentIdentifier }.toSet()
                    def query = project.dependencies.createArtifactResolutionQuery().forComponents(ids)
                    poms = pomFiles(query)
                }
                def rows = artifacts.collect { artifact ->
                    def id = artifact.id.componentIdentifier
                    def row = [group: id.group, name: id.module, version: id.version, path: artifact.file.absolutePath]
                    if (poms.containsKey(id)) {
                        row.pom = poms[id]
                    }
                    row
                }
                report.setText(JsonOutput.toJson(rows), 'UTF-8')
            }
        }
    }
}
"""


@dataclass(frozen=True)
class Dependency:
    kind: str
    name: str
    version: str
    license: str
    source: str
    texts: tuple[tuple[str, str], ...]
    attribution: str = ""

    @property
    def display(self):
        return f"{self.name} {self.version} — {self.license}"


def license_text(data):
    return "\n".join(line.rstrip() for line in data.decode("utf-8-sig").splitlines()).strip("\n")


def read_text(path):
    if path.stat().st_size > TEXT_LIMIT:
        raise ValueError(f"License file exceeds {TEXT_LIMIT} bytes: {path}")
    return license_text(path.read_bytes())


def check_expression(expression):
    identifiers = set(re.findall(r"[A-Za-z][A-Za-z0-9.\-]*", expression)) - {"AND", "OR"}
    if not identifiers or identifiers - ALLOWED_LICENSES or not re.fullmatch(r"[\w .()\-]+", expression):
        raise ValueError(f"Review the license expression before updating the allowlist: {expression}")
    return expression


def runtime_crates(metadata):
    packages = {package["id"]: package for package in metadata["packages"]}
    nodes = {node["id"]: node for node in metadata["resolve"]["nodes"]}
    workspace = set(metadata["workspace_members"])
    root = metadata["resolve"]["root"]
    if root not in workspace or packages[root]["name"] != "native-bridge":
        raise ValueError("Cargo metadata must resolve from the native-bridge manifest")
    pending = [root]
    visited = set()
    while pending:
        package_id = pending.pop()
        if package_id in visited:
            continue
        visited.add(package_id)
        package = packages[package_id]
        if any("proc-macro" in target["kind"] for target in package["targets"]):
            continue
        if package_id not in workspace:
            yield package
        pending.extend(
            dependency["pkg"]
            for dependency in nodes[package_id]["deps"]
            if any(edge["kind"] is None for edge in dependency["dep_kinds"])
        )


def sqlite_dependency(directory):
    # rusqlite's bundled, non-SQLCipher feature compiles this amalgamation.
    with (directory / "sqlite3" / "sqlite3.c").open(encoding="utf-8") as source:
        header = source.read(24_576)
    version = re.search(r'^#define SQLITE_VERSION\s+"([\d.]+)"', header, re.MULTILINE)
    statement = re.search(r"^\*\* The author disclaims copyright.*?(?=^\*{8})", header, re.M | re.S)
    if not version or not statement:
        raise ValueError(f"Review the bundled SQLite version and copyright notice in {directory}")
    notice = "\n".join(line.removeprefix("**").lstrip() for line in statement[0].strip().splitlines())
    return Dependency(
        "Bundled source", "SQLite (via libsqlite3-sys)", version[1],
        "LicenseRef-SQLite-Public-Domain", "https://www.sqlite.org/copyright.html",
        (("sqlite3/sqlite3.c copyright statement", notice),),
    )


def rust_dependencies(apache, *, resolve=False):
    features = ["minimal", "storage", "network"]
    with (ROOT / "rust/bridge/Cargo.toml").open("rb") as manifest:
        if "demo" in tomllib.load(manifest)["features"]:
            features.append("demo")
    packages = {}
    offline = [] if resolve else ["--offline"]
    for target in ANDROID_TARGETS:
        metadata = subprocess.check_output(
            [
                "cargo", "metadata", *offline, "--locked", "--format-version", "1",
                "--manifest-path", "rust/bridge/Cargo.toml", "--filter-platform", target,
                "--no-default-features", "--features", ",".join(features),
            ],
            cwd=ROOT, timeout=300 if resolve else 120,
        )
        for package in runtime_crates(json.loads(metadata)):
            packages[package["id"]] = package

    for package in packages.values():
        name, version = package["name"], package["version"]
        source = f"https://crates.io/crates/{name}/{version}"
        directory = Path(package["manifest_path"]).parent
        files = {file for file in directory.rglob("*") if file.is_file() and LICENSE_FILE.fullmatch(file.name)}
        if package["license_file"]:
            files.add(directory / package["license_file"])
        texts = tuple((file.relative_to(directory).as_posix(), read_text(file)) for file in sorted(files))
        if (supplement := RUST_SUPPLEMENTS.get((name, version))) is not None:
            upstream, filename = supplement
            texts += (("LICENSE-APACHE", apache), ("LICENSE-MIT", read_text(NOTICES / "sources" / filename)))
            source = upstream
        if not texts:
            raise ValueError(f"Supply the upstream license and attribution for {name} {version}")
        expression = check_expression((package["license"] or "").replace("/", " OR "))
        yield Dependency("Rust crate", name, version, expression, source, texts)
        if name == "libsqlite3-sys":
            yield sqlite_dependency(directory)


def maven_parts(*values):
    if not all(isinstance(value, str) and MAVEN_PART.fullmatch(value) for value in values):
        raise ValueError(f"Invalid Maven coordinate: {values}")
    return values


def maven_pom_path(value, coordinates):
    if not isinstance(value, str) or not value:
        raise ValueError(f"Missing Gradle POM path for {':'.join(coordinates)}")
    path = Path(value)
    _, artifact, version = coordinates
    if (
        not path.is_absolute()
        or tuple(path.parts[-5:-2]) != coordinates
        or path.name != f"{artifact}-{version}.pom"
    ):
        raise ValueError(f"Unexpected Gradle POM path for {':'.join(coordinates)}: {path}")
    return path


def maven_info(cache, coordinates, visited=frozenset(), *, poms=(), resolve=False):
    if coordinates in visited or len(visited) >= 12:
        raise ValueError(f"Invalid Maven parent chain for {':'.join(coordinates)}")
    group, artifact, version = coordinates
    module_cache = cache.joinpath(*coordinates)
    pattern = f"*/{artifact}-{version}.pom"
    candidates = set(module_cache.glob(pattern)).union(poms)
    if not candidates and resolve:
        pom = resolve_parent_pom(coordinates)
        candidates = {pom, *module_cache.glob(pattern)}
    if not candidates:
        raise ValueError(f"Missing cached Maven POM for {':'.join(coordinates)}")
    data = None
    for path in sorted(candidates):
        with path.open("rb") as pom:
            contents = pom.read(TEXT_LIMIT + 1)
        if len(contents) > TEXT_LIMIT:
            raise ValueError(f"Maven POM exceeds {TEXT_LIMIT} bytes: {path}")
        if data is not None and data != contents:
            raise ValueError(f"Conflicting Maven POMs for {':'.join(coordinates)}")
        data = contents
    project = ET.fromstring(data)
    if project.tag.rsplit("}", 1)[-1] != "project":
        raise ValueError(f"Invalid Maven POM for {':'.join(coordinates)}")
    urls = frozenset(
        license.findtext("{*}url", default="").strip()
        for license in project.findall("./{*}licenses/{*}license")
    )
    source = project.findtext("./{*}scm/{*}url") or project.findtext("{*}url") or ""
    if source and not source.startswith(("https://", "http://")):
        source = ""
    organization = project.findtext("./{*}organization/{*}name")
    developers = [
        developer.findtext("{*}organization") or developer.findtext("{*}name")
        for developer in project.findall("./{*}developers/{*}developer")
    ]
    parties = sorted({value.strip() for value in [organization, *developers] if value and value.strip()})
    copyrights = tuple(sorted(set(re.findall(r"^\s*(Copyright[^\r\n]+)", data.decode("utf-8"), re.M | re.I))))
    parent = project.find("{*}parent")
    if parent is not None and (not urls or not source or not parties):
        parent_id = maven_parts(*(parent.findtext(f"{{*}}{field}") for field in ("groupId", "artifactId", "version")))
        priors = maven_info(cache, parent_id, visited | {coordinates}, resolve=resolve)
        urls = urls or priors[0]
        source = source or priors[1]
        parties = parties or priors[2]
        copyrights = tuple(sorted(set(copyrights + priors[3])))
    # Keep Maven project URLs independently attributable when upstream omits SCM data.
    source = source or f"https://central.sonatype.com/artifact/{group}/{artifact}/{version}"
    return urls, source, parties, copyrights


def zip_member(archive, entry, limit):
    if entry.file_size > limit:
        raise ValueError(f"Archived license or JAR exceeds {limit} bytes: {entry.filename}")
    return archive.read(entry)


def archive_texts(archive, prefix=""):
    for member in sorted(archive.infolist(), key=lambda item: item.filename):
        filename = member.filename
        if member.is_dir():
            continue
        if LICENSE_FILE.fullmatch(filename.rsplit("/", 1)[-1]):
            yield (prefix + filename, license_text(zip_member(archive, member, TEXT_LIMIT)))
        if not prefix and (filename == "classes.jar" or (filename.startswith("libs/") and filename.endswith(".jar"))):
            with zipfile.ZipFile(io.BytesIO(zip_member(archive, member, ARCHIVE_LIMIT))) as nested:
                yield from archive_texts(nested, f"{filename}!/")


def android_dependencies(rows, apache, *, resolve=False):
    if not rows:
        raise ValueError("The Gradle release artifact report is empty")
    artifacts = {}
    poms = {}
    for row in rows:
        coordinates = maven_parts(row["group"], row["name"], row["version"])
        path = Path(row["path"])
        if not path.is_absolute() or tuple(path.parts[-5:-2]) != coordinates:
            raise ValueError(f"Expected an original Gradle cache path for {':'.join(coordinates)}: {path}")
        if path.suffix not in {".aar", ".jar"}:
            raise ValueError(f"Unsupported Android runtime artifact: {path}")
        artifacts.setdefault(coordinates, set()).add(path)
        if resolve:
            poms.setdefault(coordinates, set()).add(maven_pom_path(row.get("pom"), coordinates))

    for coordinates, paths in sorted(artifacts.items()):
        caches = {path.parents[4] for path in paths}
        if len(caches) != 1:
            raise ValueError(f"Multiple Gradle module caches for {':'.join(coordinates)}")
        urls, source, parties, copyrights = maven_info(
            caches.pop(), coordinates, poms=poms.get(coordinates, ()), resolve=resolve,
        )
        if not urls or not urls <= APACHE_URLS:
            raise ValueError(f"Review the published Maven license for {':'.join(coordinates)}: {sorted(urls)}")
        texts = [("Published POM license", apache)]
        texts.extend(("POM copyright", text) for text in copyrights)
        for path in sorted(paths):
            with zipfile.ZipFile(path) as artifact:
                texts.extend(archive_texts(artifact))
        group, name, version = coordinates
        yield Dependency("Android library", f"{group}:{name}", version, "Apache-2.0", source, tuple(texts), ", ".join(parties))


def resolve_parent_pom(coordinates):
    rows = resolve_android(resolve=True, parent=coordinates)
    if len(rows) != 1 or maven_parts(rows[0]["group"], rows[0]["name"], rows[0]["version"]) != coordinates:
        raise ValueError(f"Expected one Gradle POM for {':'.join(coordinates)}")
    return maven_pom_path(rows[0]["path"], coordinates)


def resolve_android(*, resolve=False, parent=None):
    with tempfile.TemporaryDirectory(prefix="android-notices-") as temp:
        init = Path(temp) / "runtime.gradle"
        init.write_text(GRADLE_INIT, encoding="utf-8")
        report = Path(temp) / "artifacts.json"
        options = ["-Dnotices.resolve=true"] if resolve else ["--offline"]
        if parent is not None:
            options.append(f"-Dnotices.parent={':'.join(parent)}")
        subprocess.run(
            [
                dev.gradle_wrapper(), *options, "--no-configuration-cache",
                "--console=plain", "--init-script", str(init), f"-Dnotices.report={report}",
                ":app:printNoticesRuntimeArtifacts", "-Ppreset=full", "-Pstorage=true",
                "-Pimages=true", "-Pnetwork=true", "-Plinks=true", "-Pnotifications=true",
            ],
            cwd=dev.ANDROID, env=dev.android_environment(), check=True, timeout=600 if resolve else 180,
        )
        return json.loads(report.read_bytes())


def normalize_apache(text):
    return " ".join(text.split()).replace("https://www.apache.org/", "http://www.apache.org/")


def compact_apache(label, text, canonical):
    """Use one Apache text when the terms match and retain any appendix attribution."""
    body, mark, appendix = normalize_apache(text).partition("APPENDIX:")
    canon_body, _, canon_appendix = normalize_apache(canonical).partition("APPENDIX:")
    if body.strip() != canon_body.strip():
        return ((label, text),)
    if not mark:
        return ((label, canonical),)
    match = APACHE_APPENDIX.fullmatch(mark + appendix)
    control = APACHE_APPENDIX.fullmatch("APPENDIX:" + canon_appendix)
    if not match or not control:
        return ((label, text),)
    before = match["before"].replace('"{}"', '"[]"')
    if before != control["before"] or match["after"] != control["after"]:
        return ((label, text),)
    copyright = match["copyright"]
    if copyright in APACHE_SAMPLE_COPYRIGHTS:
        return ((label, canonical),)
    return ((label, canonical), (f"{label} copyright", copyright.replace(" Copyright ", "\nCopyright ")))


def render(dependencies, apache):
    inventory = []
    rows = []
    blocks = {" ".join(apache.split()): ("1", apache)}
    packages = set()
    for dependency in sorted(dependencies, key=lambda item: (item.kind, item.name.casefold(), item.version)):
        package = (dependency.kind, dependency.name, dependency.version)
        if package in packages:
            raise ValueError(f"Duplicate dependency identity: {dependency.display}")
        packages.add(package)
        inventory.append(dependency.display)
        rows.extend((dependency.display, f"  {dependency.kind}. Upstream: {dependency.source}"))
        if dependency.attribution:
            rows.append(f"  Published project attribution: {dependency.attribution}")
        seen = set()
        texts = (block for label, text in dependency.texts for block in compact_apache(label, text, apache))
        for label, license_body in texts:
            key = " ".join(license_body.split())
            if not key:
                raise ValueError(f"Empty license notice for {dependency.display}: {label}")
            if key in seen:
                continue
            seen.add(key)
            if key not in blocks:
                blocks[key] = (str(len(blocks) + 1), license_body)
            rows.append(f"  {label}: Text {blocks[key][0]}")
        rows.append("")

    output = [
        "Third-party notices",
        "",
        "This inventory covers the template's Android modules and all supported ABIs.",
        "It lists dependency inputs before linking and shrinking.",
        "Some inputs contribute code only when a particular module or preset is enabled.",
        "",
        *rows,
        "License and notice texts",
        "",
    ]
    for number, content in blocks.values():
        output.extend((f"Text {number}", "-" * 40, content, ""))
    return {
        "inventory.txt": "\n".join(inventory) + "\n",
        "THIRD-PARTY-NOTICES.txt": "\n".join(output),
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="fail if the checked-in output is stale")
    parser.add_argument(
        "--resolve", action="store_true",
        help="allow Cargo and Gradle to populate dependency caches from configured repositories",
    )
    parser.add_argument("--android-artifacts", type=Path, help="reuse a local full release artifact JSON report")
    args = parser.parse_args(argv)
    try:
        apache = read_text(NOTICES / "sources" / "Apache-2.0.txt")
        rows = (
            json.loads(args.android_artifacts.read_bytes()) if args.android_artifacts
            else resolve_android(resolve=args.resolve)
        )
        outputs = render(
            [
                *android_dependencies(rows, apache, resolve=args.resolve and args.android_artifacts is None),
                *rust_dependencies(apache, resolve=args.resolve),
            ],
            apache,
        )
        if args.check:
            stale = [
                filename for filename, content in outputs.items()
                if not (path := NOTICES / filename).is_file() or path.read_bytes() != content.encode("utf-8")
            ]
            if stale:
                raise ValueError(f"Stale notices: {', '.join(stale)}. Regenerate with scripts/build/notices.py.")
        else:
            # Generate and validate both outputs before replacing either checked-in file.
            with tempfile.TemporaryDirectory(prefix=".notices-", dir=NOTICES) as temp:
                for filename, content in outputs.items():
                    (Path(temp) / filename).write_bytes(content.encode("utf-8"))
                for filename in outputs:
                    os.replace(Path(temp) / filename, NOTICES / filename)
        verb = "Verified" if args.check else "Generated"
        print(f"{verb} {len(outputs['inventory.txt'].splitlines())} dependency notices.")
    except (OSError, ValueError, KeyError, TypeError, ET.ParseError, zipfile.BadZipFile,
            subprocess.SubprocessError, dev.DevError) as error:
        parser.exit(1, f"notices: {error}\n")


if __name__ == "__main__":
    main()
