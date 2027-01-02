import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


class SyncFdWaitTest(unittest.TestCase):
    def test_ready_pending_invalid_and_hangup(self):
        compiler = shutil.which(os.environ.get("CC", "cc"))
        self.assertIsNotNone(compiler)
        includes = Path(__file__).resolve().parents[2] / "app/src/main/cpp/waylandcomp/src"
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "test.c"
            source.write_text(r"""
#include "sync_fd_wait.h"
#include <assert.h>
#include <unistd.h>

int main(void) {
    int fds[2];
    assert(pipe(fds) == 0);
    assert(dd_sync_fd_ready(fds[0], 0) == 0);
    assert(dd_sync_fd_ready(fds[0], 1) == 0);
    assert(write(fds[1], "x", 1) == 1);
    assert(dd_sync_fd_ready(fds[0], 0) == 1);
    char data;
    assert(read(fds[0], &data, 1) == 1);
    assert(dd_sync_fd_ready(fds[0], 0) == 0);
    assert(close(fds[1]) == 0);
    assert(dd_sync_fd_ready(fds[0], 0) == 0);
    assert(close(fds[0]) == 0);
    assert(dd_sync_fd_ready(fds[0], 0) == 0);
    assert(dd_sync_fd_ready(-1, 0) == 0);
}
""")
            binary = Path(tmp) / "test"
            subprocess.run([compiler, "-std=c11", "-Wall", "-Wextra", "-Werror", "-UNDEBUG",
                            "-I", str(includes), str(source), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=5)


if __name__ == "__main__":
    unittest.main()
