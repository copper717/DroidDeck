import json
import pathlib
import shutil
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[1] / "benchmark" / "fixed_work.c"


@unittest.skipUnless(shutil.which("cc"), "requires a native C compiler")
class FixedWorkBenchmarkTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.binary = pathlib.Path(self.tmp.name) / "benchmark"
        subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-pthread",
                        str(SOURCE), "-o", str(self.binary)], check=True)

    def run_benchmark(self, *args):
        result = subprocess.run([str(self.binary), "--quick", *args], check=True,
                                capture_output=True, text=True, timeout=30)
        return [json.loads(line) for line in result.stdout.splitlines()]

    def test_fixed_work_and_checksums(self):
        first = self.run_benchmark()
        second = self.run_benchmark()
        self.assertEqual(first[0], second[0])
        self.assertEqual(first[-1], {"event": "end", "complete": True})
        self.assertEqual(len(first), 8)
        for a, b in zip(first[1:-1], second[1:-1]):
            self.assertGreater(a.pop("elapsed_ms"), 0)
            self.assertGreater(b.pop("elapsed_ms"), 0)
            self.assertGreater(a.pop("start_unix_ms"), 0)
            self.assertGreater(b.pop("start_unix_ms"), 0)
            self.assertEqual(a, b)
            self.assertEqual(a["steps"], a["threads"] * 4096)
        self.assertEqual([a["threads"] for a in first[1:-1]], [1, 4] * 3)
        self.assertEqual({a["checksum"] for a in first[1:-1:2]}, {"4dd2089936102a89"})
        self.assertEqual({a["checksum"] for a in first[2:-1:2]}, {"a782e691d719b3bb"})

    def test_export(self):
        output = pathlib.Path(self.tmp.name) / "benchmark.log"
        self.assertEqual(self.run_benchmark("--output", str(output)), [])
        self.assertTrue(json.loads(output.read_text().splitlines()[-1])["complete"])

    def test_invalid_arguments(self):
        result = subprocess.run([str(self.binary), "--unknown"], capture_output=True)
        self.assertEqual(result.returncode, 2)

    def test_invalid_output(self):
        result = subprocess.run([str(self.binary), "--quick", "--output", str(pathlib.Path(self.tmp.name) / "missing" / "log")],
                                capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b'cannot open output', result.stderr)
