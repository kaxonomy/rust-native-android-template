#!/usr/bin/env python3
"""Compare host/JNI logs, AndroidX Benchmark JSON or a verified APK size report."""

import argparse
import json
import math
import re
import statistics
import sys
from pathlib import Path

SAMPLE = re.compile(r"\bBENCH ([a-z0-9_]+) (\d+) (\d+) (\d+)\s*$")


def positive(value):
    if type(value) not in (int, float) or not math.isfinite(value) or value <= 0:
        raise ValueError(f"Expected a finite positive measurement, got {value!r}.")
    return value


def read_log(source):
    values = {}
    for line in source.splitlines():
        match = SAMPLE.search(line)
        if not match:
            continue
        name, p50, p95, count = match.groups()
        low, high = positive(int(p50)), positive(int(p95))
        if low > high or int(count) < 1 or f"{name}.p50_ns" in values:
            raise ValueError(f"Invalid or duplicate BENCH measurement for {name}.")
        values[f"{name}.p50_ns"] = low
        values[f"{name}.p95_ns"] = high
    if not values:
        raise ValueError("Missing BENCH lines. Supply one run per file.")
    return {"format": "bench"}, values


def read_androidx(report):
    device = report["context"]["build"]
    context = {
        "format": "androidx",
        "fingerprint": device["fingerprint"],
        "compilationMode": report["context"]["compilationMode"],
        "artMainlineVersion": report["context"]["artMainlineVersion"],
    }
    values = {}
    for test in report["benchmarks"]:
        prefix = f"{test['className']}.{test['name']}."
        measurements = {
            name + ".median": data["median"]
            for name, data in test["metrics"].items()
            if name.startswith(("timeTo", "memory"))
        }
        # Overrun can be negative. CPU render time is positive on every supported API.
        for name, data in test["sampledMetrics"].items():
            if name == "frameDurationCpuMs":
                measurements[name + ".p95"] = data["P95"]
        if not measurements:
            raise ValueError(f"No startup, memory or frame measurements for {test['name']}.")
        for key, value in measurements.items():
            if prefix + key in values:
                raise ValueError("Multiple results for one benchmark. Use a single configuration.")
            values[prefix + key] = positive(value)
    if not values:
        raise ValueError("Empty AndroidX benchmark results.")
    return context, values


def read_result(path):
    source = path.read_text(encoding="utf-8")
    if not source.lstrip().startswith("{"):
        return read_log(source)
    report = json.loads(source)
    if "benchmarks" in report:
        return read_androidx(report)
    context = {key: report[key] for key in ("variant", "preset", "configured_modules")}
    context["format"] = "apk"
    values = {"apk_bytes": positive(report["apk_bytes"])}
    for library in report["native_libraries"]:
        name = library["path"]
        if name in values:
            raise ValueError(f"Duplicate native library {name}.")
        values[name] = positive(library["uncompressed_bytes"])
    if len(values) == 1:
        raise ValueError("Missing native library measurements.")
    return context, values


def summarize(paths):
    context, first = read_result(paths[0])
    runs = [first]
    for path in paths[1:]:
        other, values = read_result(path)
        if context != other or first.keys() != values.keys():
            raise ValueError(f"Incompatible run {path}.")
        runs.append(values)
    return {
        "context": context,
        "values": {name: statistics.median(run[name] for run in runs) for name in sorted(first)},
    }


def compare(reference, current, tolerance):
    if current["context"] != reference["context"]:
        raise ValueError("The device or artifact configuration changed. Use a matching baseline.")
    old, new = reference["values"], current["values"]
    if old.keys() != new.keys():
        raise ValueError(f"Measurement set changed: {', '.join(sorted(old.keys() ^ new.keys()))}.")
    passed = True
    for key, value in new.items():
        previous = positive(old[key])
        delta = 100 * (value - previous) / previous
        slow = delta > tolerance
        print(f"{'REGRESSION' if slow else 'OK'} {key} {previous:g} -> {value:g} ({delta:+.1f}%)")
        passed &= not slow
    return passed


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("runs", type=Path, nargs="+", help="one file per independent run")
    parser.add_argument("--record", action="store_true", help="create a new baseline, never overwrite")
    parser.add_argument("--tolerance", type=float, default=20, help="allowed increase in percent")
    args = parser.parse_args(argv)
    if not math.isfinite(args.tolerance) or args.tolerance < 0:
        parser.error("Set a finite, non-negative tolerance.")
    try:
        current = summarize(args.runs)
        if args.record:
            with args.baseline.open("x", encoding="utf-8", newline="\n") as output:
                json.dump(current, output, indent=2, sort_keys=True, allow_nan=False)
                output.write("\n")
            return 0
        reference = json.loads(args.baseline.read_text(encoding="utf-8"))
        return 0 if compare(reference, current, args.tolerance) else 1
    except (OSError, KeyError, ValueError, TypeError, AttributeError, OverflowError) as error:
        print(f"Cannot compare measurements: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
