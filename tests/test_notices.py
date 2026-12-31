import contextlib
import io
import json
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from scripts.build import notices


class NoticesTests(unittest.TestCase):
    def setUp(self):
        self.apache = notices.read_text(notices.NOTICES / "sources" / "Apache-2.0.txt")

    def test_cargo_runtime_graph_skips_test_build_and_proc_macro_edges(self):
        def package(name, kind="lib"):
            return {"id": name, "name": name, "targets": [{"kind": [kind]}]}

        def edge(name, kind=None):
            return {"pkg": name, "dep_kinds": [{"kind": kind}]}

        def node(name, *deps):
            return {"id": name, "deps": list(deps)}

        root = "native-bridge"
        metadata = {
            "workspace_members": [root, "app"],
            "packages": [
                package(root), package("app"), package("android"), package("macro", "proc-macro"),
                package("macro-helper"), package("dev"), package("build"),
            ],
            "resolve": {
                "root": root,
                "nodes": [
                    node(root, edge("app"), edge("dev", "dev"), edge("build", "build")),
                    node("app", edge("android"), edge("macro")),
                    node("macro", edge("macro-helper")), node("android"),
                ],
            },
        }
        self.assertEqual([item["id"] for item in notices.runtime_crates(metadata)], ["android"])

    def test_cargo_metadata_resolves_only_when_requested_and_keeps_the_lock(self):
        for resolve in (False, True):
            with (
                self.subTest(resolve=resolve),
                patch.object(notices.subprocess, "check_output", return_value=b"{}") as cargo,
                patch.object(notices, "runtime_crates", return_value=[]),
            ):
                self.assertEqual(list(notices.rust_dependencies(self.apache, resolve=resolve)), [])
                self.assertEqual(cargo.call_count, len(notices.ANDROID_TARGETS))
                for invocation, target in zip(cargo.call_args_list, notices.ANDROID_TARGETS):
                    command = invocation.args[0]
                    self.assertEqual(command[:2], ["cargo", "metadata"])
                    self.assertIn("--locked", command)
                    self.assertEqual("--offline" in command, not resolve)
                    self.assertEqual(command[command.index("--filter-platform") + 1], target)

    def test_gradle_resolves_only_when_requested_and_runs_only_the_artifact_task(self):
        def write_report(command, **_):
            report = next(part.split("=", 1)[1] for part in command if str(part).startswith("-Dnotices.report="))
            Path(report).write_text(json.dumps(rows, ensure_ascii=False), encoding="utf-8")

        project = Path(self.enterContext(tempfile.TemporaryDirectory(prefix="Notices project ")))
        rows = [{"path": str(project / "Gradle cache λ" / "library.aar")}]
        wrapper = project / ("gradlew.bat" if notices.dev.WINDOWS else "gradlew")
        for resolve in (False, True):
            with (
                self.subTest(resolve=resolve),
                patch.object(notices.dev, "gradle_wrapper", return_value=wrapper),
                patch.object(notices.dev, "android_environment", return_value={}),
                patch.object(notices.subprocess, "run", side_effect=write_report) as gradle,
            ):
                self.assertEqual(notices.resolve_android(resolve=resolve), rows)
                command = gradle.call_args.args[0]
                self.assertEqual(command[0], wrapper)
                self.assertEqual("--offline" in command, not resolve)
                self.assertEqual("-Dnotices.resolve=true" in command, resolve)
                self.assertFalse(any(part.startswith("-Dnotices.parent=") for part in command[1:]))
                self.assertEqual(
                    [part for part in command[1:] if part.startswith(":")],
                    [":app:printNoticesRuntimeArtifacts"],
                )
                self.assertIn("-Ppreset=full", command)
                self.assertIn("-Pimages=true", command)
                self.assertIn("-Pnetwork=true", command)
                self.assertNotIn("--write-locks", command)
                self.assertNotIn("--update-locks", command)

    def test_gradle_requests_the_exact_parent_pom(self):
        cache = Path(self.enterContext(tempfile.TemporaryDirectory()))
        pom = cache / "example.group" / "parent" / "3" / "hash" / "parent-3.pom"
        coordinates = ("example.group", "parent", "3")

        def write_report(command, **_):
            report = next(part.split("=", 1)[1] for part in command[1:] if part.startswith("-Dnotices.report="))
            Path(report).write_text(
                json.dumps([{"group": "example.group", "name": "parent", "version": "3", "path": str(pom)}]),
                encoding="utf-8",
            )

        with (
            patch.object(notices.dev, "gradle_wrapper", return_value=cache / "gradlew"),
            patch.object(notices.dev, "android_environment", return_value={}),
            patch.object(notices.subprocess, "run", side_effect=write_report) as gradle,
        ):
            self.assertEqual(notices.resolve_parent_pom(coordinates), pom)
            self.assertIn("-Dnotices.parent=example.group:parent:3", gradle.call_args.args[0])
            self.assertNotIn("--offline", gradle.call_args.args[0])

    def test_android_inherits_parent_license_and_preserves_nested_notices(self):
        cache = Path(self.enterContext(tempfile.TemporaryDirectory(prefix="License cache λ ")))
        parent = cache / "example.group" / "parent" / "3" / "hash"
        child = cache / "example.group" / "library" / "9" / "hash"
        parent.mkdir(parents=True)
        child.mkdir(parents=True)
        (parent / "parent-3.pom").write_text(
            '<project xmlns="http://maven.apache.org/POM/4.0.0">'
            "<organization><name>Example Authors</name></organization>"
            "<licenses><license><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>"
            "</license></licenses></project>",
            encoding="utf-8",
        )
        (child / "library-9.pom").write_text(
            "<project><parent><groupId>example.group</groupId><artifactId>parent</artifactId>"
            "<version>3</version></parent></project>",
            encoding="utf-8",
        )
        classes = io.BytesIO()
        with ZipFile(classes, "w") as embedded:
            embedded.writestr("META-INF/NOTICE.txt", "Copyright 2026 Example Authors")
            embedded.writestr("META-INF/unrelated.file", "Ignore this")
        archive = child / "library-9.aar"
        with ZipFile(archive, "w") as aar:
            aar.writestr("classes.jar", classes.getvalue())
        rows = [{"group": "example.group", "name": "library", "version": "9", "path": str(archive)}]
        dependency, = notices.android_dependencies(rows, self.apache)
        self.assertEqual(dependency.display, "example.group:library 9 — Apache-2.0")
        self.assertEqual(dependency.attribution, "Example Authors")
        self.assertIn(
            ("classes.jar!/META-INF/NOTICE.txt", "Copyright 2026 Example Authors"),
            dependency.texts,
        )

    def test_online_notices_use_reported_pom_and_resolve_missing_parents(self):
        directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        coordinates = ("example.group", "library", "9")
        archive = directory.joinpath("runtime-cache", *coordinates, "artefact", "library-9.aar")
        archive.parent.mkdir(parents=True)
        with ZipFile(archive, "w"):
            pass
        pom_cache = directory / "pom-cache"
        child = pom_cache.joinpath(*coordinates, "hash", "library-9.pom")
        child.parent.mkdir(parents=True)
        child.write_text(
            "<project><parent><groupId>example.group</groupId><artifactId>parent</artifactId>"
            "<version>3</version></parent></project>",
            encoding="utf-8",
        )
        parent_id = ("example.group", "parent", "3")
        parent = pom_cache.joinpath(*parent_id, "hash", "parent-3.pom")
        parent.parent.mkdir(parents=True)
        parent.write_text(
            "<project><organization><name>Example Authors</name></organization>"
            "<licenses><license><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>"
            "</license></licenses></project>",
            encoding="utf-8",
        )
        rows = [{"group": "example.group", "name": "library", "version": "9", "path": str(archive), "pom": str(child)}]

        with patch.object(notices, "resolve_parent_pom", return_value=parent) as resolve_parent:
            with self.assertRaisesRegex(ValueError, "Missing cached Maven POM for example.group:library:9"):
                list(notices.android_dependencies(rows, self.apache))
            resolve_parent.assert_not_called()
            dependency, = notices.android_dependencies(rows, self.apache, resolve=True)
            resolve_parent.assert_called_once_with(parent_id)
        self.assertEqual(dependency.display, "example.group:library 9 — Apache-2.0")
        self.assertEqual(dependency.attribution, "Example Authors")

    def test_maven_pom_rejects_conflicting_oversized_and_malformed_data(self):
        cache = Path(self.enterContext(tempfile.TemporaryDirectory()))
        coordinates = ("example.group", "library", "9")
        cached = cache.joinpath(*coordinates, "hash", "library-9.pom")
        resolved = cache.joinpath(*coordinates, "another-hash", "library-9.pom")
        for path in (cached, resolved):
            path.parent.mkdir(parents=True)
            path.write_bytes(b"<project/>")
        notices.maven_info(cache, coordinates, poms=[resolved])

        for cached_content, resolved_content, message in (
            (b"<project/>", b"<project><url>https://example.com/</url></project>", "Conflicting Maven POMs"),
            (b"<project/>", b"x" * (notices.TEXT_LIMIT + 1), "Maven POM exceeds"),
            (b"<invalid/>", b"<invalid/>", "Invalid Maven POM"),
        ):
            with self.subTest(message=message):
                cached.write_bytes(cached_content)
                resolved.write_bytes(resolved_content)
                with self.assertRaisesRegex(ValueError, message):
                    notices.maven_info(cache, coordinates, poms=[resolved], resolve=True)

    def test_apache_dedup_preserves_attribution(self):
        original = self.apache.replace("Copyright [yyyy] [name of copyright owner]", "Copyright 2026 Example Authors")
        dependency = notices.Dependency(
            "Rust crate", "example", "1.0.0", "Apache-2.0", "https://example.com/",
            (("LICENSE", original), ("NOTICE", "example-specific notice")),
        )
        outputs = notices.render([dependency], self.apache)
        document = outputs["THIRD-PARTY-NOTICES.txt"]
        self.assertEqual(outputs["inventory.txt"], "example 1.0.0 — Apache-2.0\n")
        self.assertEqual(document.count("TERMS AND CONDITIONS FOR USE, REPRODUCTION"), 1)
        self.assertIn("Copyright 2026 Example Authors", document)
        self.assertIn("example-specific notice", document)

    def test_unreviewed_license_fails_closed(self):
        with self.assertRaisesRegex(ValueError, "before updating the allowlist"):
            notices.check_expression("MIT OR AGPL-3.0-only")

    def test_check_detects_stale_output_without_writing(self):
        destination = Path(self.enterContext(tempfile.TemporaryDirectory(prefix="Notice output ")))
        (destination / "sources").mkdir()
        (destination / "sources" / "Apache-2.0.txt").write_text(self.apache, encoding="utf-8")
        (destination / "inventory.txt").write_text("Previous inventory\n", encoding="utf-8")
        report = destination / "report.json"
        report.write_text(json.dumps([]), encoding="utf-8")
        for options, resolve, reuse_report in (
            ([], False, False),
            (["--resolve"], True, False),
            (["--resolve", "--android-artifacts", str(report)], True, True),
        ):
            with (
                self.subTest(options=options),
                patch.object(notices, "NOTICES", destination),
                patch.object(notices, "resolve_android", return_value=[]) as gradle,
                patch.object(notices, "android_dependencies", return_value=[]) as android,
                patch.object(notices, "rust_dependencies", return_value=[]) as cargo,
                contextlib.redirect_stderr(io.StringIO()) as error,
            ):
                with self.assertRaises(SystemExit) as exit_code:
                    notices.main(["--check", *options])
                self.assertEqual(exit_code.exception.code, 1)
                self.assertIn("Stale notices", error.getvalue())
                self.assertEqual((destination / "inventory.txt").read_text(encoding="utf-8"), "Previous inventory\n")
                self.assertFalse((destination / "THIRD-PARTY-NOTICES.txt").exists())
                cargo.assert_called_once_with(self.apache, resolve=resolve)
                android.assert_called_once_with([], self.apache, resolve=resolve and not reuse_report)
                if reuse_report:
                    gradle.assert_not_called()
                else:
                    gradle.assert_called_once_with(resolve=resolve)

    def test_checked_in_index_covers_each_dependency_and_text_reference(self):
        inventory = (notices.NOTICES / "inventory.txt").read_text(encoding="utf-8").splitlines()
        document = (notices.NOTICES / "THIRD-PARTY-NOTICES.txt").read_text(encoding="utf-8")
        notices_index, texts = document.split("\nLicense and notice texts\n", 1)
        self.assertEqual(inventory, [line for line in notices_index.splitlines() if " — " in line])
        self.assertEqual(len(inventory), len(set(inventory)))
        self.assertEqual(
            set(re.findall(r": Text (\d+)$", notices_index, re.M)),
            set(re.findall(r"^Text (\d+)$", texts, re.M)),
        )
        for name in ("io.coil-kt.coil3:coil-network-okhttp-android ", "tracing-android ", "SQLite (via libsqlite3-sys) "):
            self.assertTrue(any(line.startswith(name) for line in inventory), name)


if __name__ == "__main__":
    unittest.main()
