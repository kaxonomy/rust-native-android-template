import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

from scripts.test import compare_performance as perf


class PerformanceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.baseline = self.root / "baseline.json"
        self.sample = self.root / "run.log"

    def cli(self, *args):
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            return perf.main([str(self.baseline), *map(str, args)])

    def test_median_of_independent_runs_and_explicit_record(self):
        logs = []
        for duration in (123, 100, 321):
            path = self.root / f"{duration}.log"
            path.write_text(f"NativeBenchmark: BENCH jni_batch {duration} 500 41\n")
            logs.append(path)
        self.assertEqual(0, self.cli("--record", *logs))
        self.assertEqual(123, json.loads(self.baseline.read_text())["values"]["jni_batch.p50_ns"])
        self.assertEqual(2, self.cli("--record", logs[2]))
        self.assertEqual(0, self.cli(logs[0]))
        self.assertEqual(1, self.cli(logs[2]))

    def test_bad_input_is_never_a_performance_pass(self):
        for source in ("", "BENCH a 10 8 1", "BENCH a 5 7 0", "BENCH a 1 1 1\nBENCH a 1 1 1"):
            self.sample.write_text(source)
            self.assertEqual(2, self.cli("--record", self.sample))
        self.assertFalse(self.baseline.exists())
        self.sample.write_text("BENCH a 1 1 1")
        self.assertEqual(0, self.cli("--record", self.sample))
        with self.assertRaises(SystemExit) as error:
            self.cli("--tolerance", "nan", self.sample)
        self.assertEqual(2, error.exception.code)
        self.sample.write_text("BENCH b 1 1 1")
        self.assertEqual(2, self.cli(self.sample))

    def test_apk_reports_guard_native_growth_and_configuration(self):
        report = {
            "preset": "standard", "variant": "release", "configured_modules": ["images"],
            "apk_bytes": 12345, "native_libraries": [{"path": "lib.so", "uncompressed_bytes": 100}],
        }
        self.sample.write_text(json.dumps(report))
        self.assertEqual(0, self.cli("--record", self.sample))
        report["native_libraries"][0]["uncompressed_bytes"] = 111
        self.sample.write_text(json.dumps(report))
        self.assertEqual(1, self.cli("--tolerance", "10", self.sample))
        report["preset"] = "full"
        self.sample.write_text(json.dumps(report))
        self.assertEqual(2, self.cli(self.sample))

    def test_androidx_startup_memory_and_slow_frames_are_independent(self):
        measurements = {"timeToInitialDisplayMs": {"median": 200}, "memoryRssAnonMaxKb": {"median": 4000}}
        frames = {"frameDurationCpuMs": {"P95": 9}, "frameOverrunMs": {"P95": -2}}
        data = {
            "context": {"build": {"fingerprint": "test-device"}, "compilationMode": "speed",
                        "artMainlineVersion": 19},
            "benchmarks": [
                {"className": "Startup", "name": "cold", "metrics": measurements, "sampledMetrics": {}},
                {"className": "List", "name": "scroll", "metrics": {}, "sampledMetrics": frames},
            ],
        }
        self.sample.write_text(json.dumps(data))
        self.assertEqual(0, self.cli("--record", self.sample))
        for metric, field in ((frames["frameDurationCpuMs"], "P95"),
                              (measurements["memoryRssAnonMaxKb"], "median"),
                              (measurements["timeToInitialDisplayMs"], "median")):
            before = metric[field]
            metric[field] = before * 1.25
            self.sample.write_text(json.dumps(data))
            self.assertEqual(1, self.cli(self.sample))
            metric[field] = before
        data["context"]["build"]["fingerprint"] = "other-device"
        self.sample.write_text(json.dumps(data))
        self.assertEqual(2, self.cli(self.sample))
