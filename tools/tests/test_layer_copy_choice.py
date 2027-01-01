import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SRC = ROOT / "app/src/main/cpp/waylandcomp/src"


class LayerCopyChoiceTest(unittest.TestCase):
    def test_exact_copy_only_for_compatible_unscaled_images(self):
        code = r'''
#include <assert.h>
#include "layer_copy_choice.h"
int main(void) {
    assert(dd_layer_copy_allowed(1, 1, 1, 1920, 1080, 1920, 1080));
    assert(!dd_layer_copy_allowed(0, 1, 1, 1920, 1080, 1920, 1080));
    assert(!dd_layer_copy_allowed(1, 0, 1, 1920, 1080, 1920, 1080));
    assert(!dd_layer_copy_allowed(1, 1, 0, 1920, 1080, 1920, 1080));
    assert(!dd_layer_copy_allowed(1, 1, 1, 1920, 1080, 1280, 720));
    assert(!dd_layer_copy_allowed(1, 1, 1, 0, 0, 0, 0));
    return 0;
}
'''
        with tempfile.TemporaryDirectory() as tmp:
            binary = pathlib.Path(tmp) / "test"
            subprocess.run(["cc", "-std=c99", "-Wall", "-Werror", "-I", str(SRC),
                            "-x", "c", "-", "-o", str(binary)], input=code, text=True, check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
