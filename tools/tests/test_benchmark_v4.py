import json
import pathlib
import runpy
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
RUNNER = runpy.run_path(str(ROOT / "linuxfs/overlay/usr/local/bin/droiddeck-benchmark"))


@unittest.skipUnless(shutil.which("cc"), "requires a C compiler")
class BenchmarkV4Test(unittest.TestCase):
    def test_native_probe_checksums_and_invalid_results(self):
        with tempfile.TemporaryDirectory() as directory:
            binary = pathlib.Path(directory) / "probe"
            result = pathlib.Path(directory) / "result.jsonl"
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-pthread",
                            str(ROOT / "benchmark/fixed_work.c"), "-o", str(binary)], check=True)
            subprocess.run([str(binary), "--diagnostics", "--output", str(result)], check=True, timeout=180)
            rows = RUNNER["load_result"](result)
            architecture = rows[0]["architecture"]
            self.assertEqual(len(RUNNER["diagnostic_rows"](result, architecture)), 27)
            rows[1]["checksum"] = "0000000000000000"
            result.write_text("\n".join(map(json.dumps, rows)) + "\n")
            with self.assertRaisesRegex(ValueError, "checksum mismatch"):
                RUNNER["diagnostic_rows"](result, architecture)
            result.write_text("\n".join(map(json.dumps, rows[:-1])) + "\n")
            with self.assertRaisesRegex(ValueError, "incomplete"):
                RUNNER["diagnostic_rows"](result, architecture)

    def test_bad_profile_combination(self):
        with tempfile.TemporaryDirectory() as directory:
            binary = pathlib.Path(directory) / "probe"
            subprocess.run(["cc", "-std=c11", "-O2", "-pthread",
                            str(ROOT / "benchmark/fixed_work.c"), "-o", str(binary)], check=True)
            self.assertEqual(subprocess.run([str(binary), "--quick", "--diagnostics"]).returncode, 2)
