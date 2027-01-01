import json
import pathlib
import runpy
import tempfile
import unittest
from unittest import mock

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

    def test_result_stays_inside_wine_c_drive(self):
        prefix = pathlib.Path("/root/compatdata/4294967294")
        win, guest = RUNNER["result_paths"](prefix)
        self.assertEqual(win, "C:\\" + guest.name)
        self.assertEqual(guest.parent, prefix / "pfx/drive_c")
        self.assertNotEqual(guest, RUNNER["result_paths"](prefix)[1])

    def test_runner_exports_partial_result_even_when_proton_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            prefix = root / ".local/share/droiddeck-benchmark/compatdata" / RUNNER["PREFIX_ID"]
            def launch(command, env):
                self.assertEqual(command[-2], "--output")
                self.assertTrue(command[-1].startswith("C:\\"))
                self.assertEqual(env["DD_BENCHMARK"], "1")
                source = prefix / "pfx/drive_c" / command[-1][3:]
                source.parent.mkdir(parents=True)
                source.write_text('{"event":"start"}\n')
                process = mock.Mock()
                process.wait.return_value = 1
                return process
            with mock.patch.object(RUNNER["main"].__globals__["subprocess"], "Popen", side_effect=launch):
                code = RUNNER["main"]({"HOME": str(root), "DD_DEBUG_DIR": str(logs)})
            self.assertEqual(code, 1)
            self.assertEqual((logs / "benchmark-workload.jsonl").read_text(), '{"event":"start"}\n')
            status = json.loads((logs / "benchmark-status.jsonl").read_text().splitlines()[-1])
            self.assertFalse(status["complete"])
            self.assertEqual(status["exit_code"], 1)
            self.assertIn("incomplete", status["output_error"])
            self.assertEqual(list((prefix / "pfx/drive_c").glob("droiddeck-benchmark-*.jsonl")), [])

    def test_runner_accepts_all_six_exported_phases(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            rows = [{"event": "start", "revision": 1, "profile": "standard", "architecture": "x86_64",
                     "words_per_worker": 1048576, "steps_per_worker": 16777216}]
            for p in range(1, 4):
                for name, n in (("single", 1), ("multi", 4)):
                    rows.append({"event": "phase", "name": name, "pass": p, "threads": n,
                                 "steps": n * 16777216, "elapsed_ms": 10, "checksum": RUNNER["CHECKSUMS"][name]})
            rows.append({"event": "end", "complete": True})
            def launch(command, env):
                prefix = pathlib.Path(command[command.index("--compatdata") + 1])
                source = prefix / "pfx/drive_c" / command[-1][3:]
                source.parent.mkdir(parents=True)
                source.write_text("\n".join(map(json.dumps, rows)))
                process = mock.Mock()
                process.wait.return_value = 0
                return process
            with mock.patch.object(RUNNER["main"].__globals__["subprocess"], "Popen", side_effect=launch):
                code = RUNNER["main"]({"HOME": str(root), "DD_DEBUG_DIR": str(logs)})
            self.assertEqual(code, 0)
            self.assertTrue(RUNNER["complete"](logs / "benchmark-workload.jsonl"))
            status = json.loads((logs / "benchmark-status.jsonl").read_text().splitlines()[-1])
            self.assertTrue(status["complete"])
            self.assertIsNone(status["output_error"])

    def test_missing_and_oversized_output_return_explicit_errors(self):
        with tempfile.TemporaryDirectory() as tmp:
            source, dest = (pathlib.Path(tmp) / name for name in ("source", "dest"))
            self.assertIn("unavailable", RUNNER["export_result"](source, dest))
            source.write_bytes(bytes(65537))
            self.assertIn("64 KiB", RUNNER["export_result"](source, dest))
            self.assertFalse(dest.exists())
