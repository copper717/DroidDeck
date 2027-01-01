import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[2]
SRC = REPO / 'app/src/main/cpp/waylandcomp/src'


class SceneStorageTest(unittest.TestCase):
    def test_inline_storage_and_heap_fallback(self):
        compiler = shutil.which(os.environ.get('CC', 'cc'))
        if compiler is None:
            self.skipTest('A host C compiler is required')
        source = (SRC / 'compositor.c').read_text()
        header = (SRC / 'vk_present.h').read_text()
        draw = header[header.index('struct vkp_draw {'):header.index('const char *vkp_gpu_name')]
        helpers = source[source.index('#define INLINE_DRAWS'):source.index('#define ZERO_COPY_FALLBACK_SIGNATURES')]
        hdr = source[source.index('struct hdr_scene {'):source.index('static struct surface *hdr_unimported_fullscreen')]
        flags = source[source.index('static unsigned char *alloc_hdr_flags'):source.index('static int hdr_plan(')]
        cursor = next(line for line in source.splitlines() if line.startswith('#define CURSOR_MAX_DRAWS '))
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / 'scene_storage.inc').write_text(
                draw + helpers + cursor + '\nstruct vkp_hdr_frame { int unused; };\n' + hdr + flags
            )
            binary = folder / 'scene-storage'
            subprocess.run([compiler, '-std=c11', '-Wall', '-Wextra', '-Werror', '-I', str(folder),
                            str(REPO / 'tools/tests/compositor_scene_storage_harness.c'),
                            '-o', str(binary)], check=True, capture_output=True, text=True)
            subprocess.run([str(binary)], check=True)


if __name__ == '__main__':
    unittest.main()
