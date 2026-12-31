#!/usr/bin/env python3
"""Refresh locked Android runtimes for all supported image and networking combinations."""

import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dev

CONFIGURATIONS = ("debug", "release", "benchmark", "debugAndroidTest")
GRAPHS = (("no-images", False, False), ("local-images", True, False), ("remote-images", True, True))


def resolve(module, name, *options):
    configuration = name + "RuntimeClasspath"
    print(f"Resolving {module} {configuration} {' '.join(options)}", flush=True)
    result = dev.invoke(
        [dev.gradle_wrapper(), "--console=plain", "--no-configuration-cache", "--write-locks",
         *options, f":{module}:dependencies", "--configuration", configuration],
        cwd=dev.ANDROID, env=dev.android_environment(), capture=True,
    )
    # The dependency-report task itself can succeed even if resolution failed.
    failures = [line for line in result.stdout.splitlines() if re.search(r"\bFAILED\b", line)]
    if failures:
        raise dev.DevError("Unresolved Android dependencies:\n" + "\n".join(failures))


def verify():
    for graph, images, network in GRAPHS:
        path = dev.ANDROID / "app" / f"gradle-{graph}.lockfile"
        contents = path.read_text(encoding="utf-8")
        if any(name + "RuntimeClasspath" not in contents for name in CONFIGURATIONS):
            raise dev.DevError(f"Missing a packaged runtime in {path}.")
        if (("io.coil-kt.coil3:coil:" in contents) != images
                or ("io.coil-kt.coil3:coil-network-okhttp:" in contents) != network):
            raise dev.DevError(f"Wrong image dependencies in {path}.")
    macro = dev.ANDROID / "macrobenchmark" / "gradle.lockfile"
    text = macro.read_text(encoding="utf-8")
    if "androidx.benchmark:benchmark-macro-junit4:" not in text or "benchmarkRuntimeClasspath" not in text:
        raise dev.DevError(f"Missing benchmark runtime in {macro}.")


def main():
    if sys.argv[1:] not in ([], ["--check"]):
        sys.exit("Usage: python scripts/build/android_locks.py [--check]")
    try:
        if not sys.argv[1:]:
            for _, images, network in GRAPHS:
                for configuration in CONFIGURATIONS:
                    resolve("app", configuration, f"-Pimages={str(images).lower()}",
                            f"-Pnetwork={str(network).lower()}")
            resolve("macrobenchmark", "benchmark")
        verify()
    except (dev.DevError, OSError) as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
