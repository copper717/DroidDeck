import io
import json
from pathlib import Path
import runpy
import shutil
import struct
import subprocess
import tarfile
import tempfile
import unittest


PACK = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'fex/pack-windows.py'))
FILES = PACK['FILES']
pack = PACK['pack']
validate_binary = PACK['validate_binary']


def pe(machine, chpe=False):
    data = bytearray(1024)
    data[:2] = b'MZ'
    struct.pack_into('<I', data, 0x3C, 0x80)
    data[0x80:0x84] = b'PE\0\0'
    struct.pack_into('<HH', data, 0x84, machine, 1)
    struct.pack_into('<HH', data, 0x94, 240, 0x2000)
    optional = 0x98
    struct.pack_into('<H', data, optional, 0x20B)
    if chpe:
        struct.pack_into('<II', data, optional + 112 + 10 * 8, 0x1000, 0xD0)
        section = optional + 240
        struct.pack_into('<IIII', data, section + 8, 0x200, 0x1000, 0x200, 0x200)
        struct.pack_into('<I', data, 0x200, 0xD0)
        struct.pack_into('<Q', data, 0x200 + 0xC8, 0x1234)
    return bytes(data)


def elf(machine=183):
    data = bytearray(64)
    data[:6] = b'\x7fELF\x02\x01'
    struct.pack_into('<HH', data, 16, 3, machine)
    return bytes(data)


class WindowsFexPackageTest(unittest.TestCase):
    def test_rejects_wrong_architectures(self):
        validate_binary(FILES[0], pe(0x8664, chpe=True))
        validate_binary(FILES[0], pe(0xA641))
        validate_binary(FILES[1], pe(0xAA64))
        validate_binary(FILES[2], elf())
        for relative, data in ((FILES[0], pe(0x8664)), (FILES[0], pe(0xAA64)),
                               (FILES[1], pe(0x8664, chpe=True)), (FILES[2], elf(62)),
                               (FILES[0], b'MZ'), (FILES[3], b'')):
            with self.subTest(relative=relative):
                with self.assertRaises(ValueError):
                    validate_binary(relative, data)

    @unittest.skipUnless(shutil.which('zstd'), 'needs zstd')
    def test_wcp_contains_the_four_matched_libraries_and_linux_profile(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            wine = folder / 'wine'
            binaries = dict(zip(FILES, (pe(0x8664, chpe=True), pe(0xAA64), elf(), elf())))
            for relative, data in binaries.items():
                file = wine / relative
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(data)
            license_file = folder / 'LICENSE'
            license_file.write_text('FEX license')
            wcp = folder / 'DD-FEXCore-2612.1-dd-test-linux.wcp'
            pack(wine, wcp, 'FEX-2612.1-dd-test', license_file)
            archive_bytes = subprocess.check_output(['zstd', '-q', '-d', '-c', str(wcp)])
            with tarfile.open(fileobj=io.BytesIO(archive_bytes)) as archive:
                profile = json.load(archive.extractfile('profile.json'))
                paths = {f'files/lib/wine/{path}' for path in FILES}
                self.assertEqual(set(archive.getnames()), paths | {'profile.json', 'FEX-LICENSE'})
                self.assertEqual(profile['type'], 'FEXCore-Linux')
                self.assertEqual(profile['versionName'], 'FEX-2612.1-dd-test')
                self.assertEqual({item['source'] for item in profile['files']}, paths)
                self.assertEqual({item['target'] for item in profile['files']}, {'${proton}/' + path for path in paths})
                for relative, data in binaries.items():
                    self.assertEqual(archive.extractfile(f'files/lib/wine/{relative}').read(), data)

            (wine / FILES[3]).unlink()
            with self.assertRaises(FileNotFoundError):
                pack(wine, folder / 'missing.wcp', 'test', license_file)
            self.assertFalse((folder / 'missing.wcp').exists())


if __name__ == '__main__':
    unittest.main()
