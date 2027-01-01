import json
import pathlib
import runpy
import tempfile
import unittest

RUNNER = runpy.run_path(str(pathlib.Path(__file__).resolve().parents[1] /
                           "linuxfs/overlay/usr/local/bin/droiddeck-benchmark"))


class BenchmarkRunnerTest(unittest.TestCase):
    def test_cpu_delta_and_source_change(self):
        before = ("proc", {0: (100, 70), 1: (200, 50), 2: (100, 20)})
        after = ("proc", {0: (200, 100), 1: (190, 60), 2: (120, 50), 3: (20, 0)})
        self.assertEqual(RUNNER["cpu_percent"](before, after), {"0": 70.0})
        self.assertEqual(RUNNER["cpu_percent"](before, ("idle_bridge", after[1])), {})

    def test_proc_parser(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / "stat"
            path.write_text("cpu  10 0 20 70 0 0 0 0\ncpu0 10 0 20 70 0 0 0 0\ncpu1 1 0 1 8 0 0 0 0\nintr 10\n")
            self.assertEqual(RUNNER["ticks"](path), {0: (100, 70), 1: (10, 8)})

    def test_requires_all_phases_correct_and_complete(self):
        rows = [{"event": "start", "revision": 1, "profile": "standard", "architecture": "x86_64",
                 "words_per_worker": 1048576, "steps_per_worker": 16777216}]
        for p in range(1, 4):
            for name, n in (("single", 1), ("multi", 4)):
                rows.append({"event": "phase", "name": name, "pass": p, "threads": n,
                             "steps": n * 16777216, "elapsed_ms": 10, "checksum": RUNNER["CHECKSUMS"][name]})
        rows.append({"event": "end", "complete": True})
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / "workload"
            def save(data):
                path.write_text("\n".join(map(json.dumps, data)))
            save(rows)
            self.assertTrue(RUNNER["complete"](path))
            save(rows[:-1])
            self.assertFalse(RUNNER["complete"](path))
            rows[3]["checksum"] = "0000000000000000"
            save(rows)
            self.assertFalse(RUNNER["complete"](path))
            rows[3] = None
            save(rows)
            self.assertFalse(RUNNER["complete"](path))

    def test_windows_path(self):
        self.assertEqual(RUNNER["windows_path"](pathlib.Path("/data/log/file.log")), "Z:\\data\\log\\file.log")
