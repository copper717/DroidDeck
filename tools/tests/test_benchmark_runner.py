import json
import pathlib
import runpy
import tempfile
import unittest
from unittest import mock

RUNNER = runpy.run_path(str(pathlib.Path(__file__).resolve().parents[1] /
                           "linuxfs/overlay/usr/local/bin/droiddeck-benchmark"))


def graphics_rows():
    rows = []
    for api in ("dx11", "dx12"):
        for scene in (0, 1, 2):
            common = {"api": api, "scene": scene}
            rows.append(dict(common, event="graphics_start"))
            rows.append(dict(common, event="graphics_init", elapsed_ms=10, shader_compile_ms=5, adapter_vendor=1, adapter_device=2, software_adapter=False))
            rows.append(dict(common,event="graphics_warmup",first_frame_ms=10,elapsed_ms=600))
            count = RUNNER["MIXED_FRAMES"] if scene == 2 else RUNNER["FRAMES"]
            for first in range(1, count+1, RUNNER["FRAME_GROUP"]):
                rows.append(dict(common, event="frames", first=first, start_unix_ms=first * 16, unix_ms=(first+59)*16, frame_ms=[16.0]*RUNNER["FRAME_GROUP"]))
            if scene == 2:
                rows.append(dict(common, event="mixed_cpu", steps=8053063680, threads=4, start_unix_ms=1, end_unix_ms=200000, complete=True))
            rows.append(dict(common, event="graphics_end"))
    return rows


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
        rows = [{"event": "start", "revision": 3, "profile": "stress", "architecture": "x86_64",
                 "words_per_worker": 1048576, "steps_per_worker": 16777216}]
        for p in range(1, RUNNER["STRESS_PASSES"] + 1):
            for name, n in (("single", 1), ("multi", 4)):
                rows.append({"event": "phase", "name": name, "pass": p, "threads": n,
                             "steps": n * 16777216, "elapsed_ms": 10, "checksum": RUNNER["CHECKSUMS"][name]})
        rows.extend(graphics_rows())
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

    def test_graphics_stats_and_incomplete_stage(self):
        rows = graphics_rows()
        summaries = RUNNER["graphics_summary"](rows)
        self.assertEqual(len(summaries), 6)
        self.assertTrue(all(stage["complete"] for stage in summaries))
        self.assertEqual(summaries[0]["fps"], 62.5)
        rows[3]["frame_ms"][0] = 100
        result = RUNNER["graphics_summary"](rows)[0]
        self.assertEqual(result["max_frame_ms"], 100)
        self.assertLess(result["low_0_1pct_fps"], result["fps"])
        rows[3]["first"] = 2
        self.assertFalse(RUNNER["graphics_summary"](rows)[0]["complete"])

    def test_overlap_reports_only_fully_concurrent_frames(self):
        results = RUNNER["graphics_summary"](graphics_rows())
        mixed = results[2]
        self.assertGreater(mixed["overlap_frames"], 0)
        self.assertLess(mixed["overlap_frames"], RUNNER["MIXED_FRAMES"])
        self.assertEqual(mixed["overlap_fps"], 62.5)
        self.assertLess(mixed["graphics_overlap_pct"], 60)

    def test_prefix_discovery_matches_exact_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            prefix = root / "compat"
            for pid, env in ((1, "WINEPREFIX=" + str(prefix / "pfx")), (2, "WINEPREFIX=" + str(prefix / "pfx-other")), (3, "STEAM_COMPAT_DATA_PATH=" + str(prefix))):
                proc = root / str(pid)
                proc.mkdir()
                (proc / "environ").write_bytes(env.encode() + b"\0")
            self.assertEqual(set(RUNNER["prefix_processes"](prefix, root)), {1, 3})

    def test_temperature_units_and_sensor_names(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            thermal = root / "thermal_zone0"
            battery = root / "battery"
            thermal.mkdir()
            battery.mkdir()
            (thermal / "type").write_text("cpu-big")
            (thermal / "temp").write_text("42300")
            (battery / "type").write_text("Battery")
            (battery / "temp").write_text("347")
            with mock.patch.object(RUNNER["temperatures"].__globals__["Path"], "glob",
                                   side_effect=[[thermal], [battery]]):
                data = RUNNER["temperatures"]()
            self.assertEqual(data["cpu_sensors"][0]["c"], 42.3)
            self.assertEqual(data["battery_c"], 34.7)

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

    def test_runner_accepts_all_stress_phases(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            rows = [{"event": "start", "revision": 3, "profile": "stress", "architecture": "x86_64",
                     "words_per_worker": 1048576, "steps_per_worker": 16777216}]
            for p in range(1, RUNNER["STRESS_PASSES"] + 1):
                for name, n in (("single", 1), ("multi", 4)):
                    rows.append({"event": "phase", "name": name, "pass": p, "threads": n,
                                 "steps": n * 16777216, "elapsed_ms": 10, "checksum": RUNNER["CHECKSUMS"][name]})
            rows.extend(graphics_rows())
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

    def test_partial_last_record_does_not_discard_completed_stages(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / "workload"
            rows = graphics_rows()
            path.write_text("\n".join(map(json.dumps, rows)) + "\n{")
            self.assertEqual(RUNNER["load_result"](path), rows)
            self.assertTrue(all(row["complete"] for row in RUNNER["graphics_summary"](RUNNER["load_result"](path))))

    def test_thread_delta_uses_identity_and_last_sampled_cpu(self):
        before = {(7, 8, 1): (10, 1, "worker"), (9, 9, 1): (3, 0, "old")}
        after = {(7, 8, 1): (18, 3, "worker"), (9, 9, 2): (20, 5, "reused")}
        self.assertEqual(RUNNER["thread_delta"](before, after),
                         [{"pid": 7, "tid": 8, "name": "worker", "last_cpu": 3, "cpu_ticks": 8}])

    def test_checkpoint_preserves_complete_lines_and_source(self):
        with tempfile.TemporaryDirectory() as tmp:
            source, dest = (pathlib.Path(tmp) / name for name in ("source", "dest"))
            source.write_bytes(b'{"event":"start"}\n{"event":')
            RUNNER["checkpoint_result"](source, dest)
            self.assertEqual(dest.read_bytes(), b'{"event":"start"}\n')
            self.assertTrue(source.exists())
            source.unlink()
            RUNNER["checkpoint_result"](source, dest)
            self.assertEqual(dest.read_bytes(), b'{"event":"start"}\n')

    def test_missing_and_oversized_output_return_explicit_errors(self):
        with tempfile.TemporaryDirectory() as tmp:
            source, dest = (pathlib.Path(tmp) / name for name in ("source", "dest"))
            self.assertIn("unavailable", RUNNER["export_result"](source, dest))
            source.write_bytes(bytes(RUNNER["MAX_RESULT_BYTES"] + 1))
            self.assertIn("1 MiB", RUNNER["export_result"](source, dest))
            self.assertFalse(dest.exists())


