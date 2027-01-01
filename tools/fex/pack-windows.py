#!/usr/bin/env python3
import argparse
import io
import json
from pathlib import Path
import struct
import subprocess
import tarfile
import tempfile


FILES = (
    'aarch64-windows/libarm64ecfex.dll',
    'aarch64-windows/libwow64fex.dll',
    'aarch64-unix/libarm64ecfex.so',
    'aarch64-unix/libwow64fex.so',
)


def pe_machine(data):
    if data[:2] != b'MZ':
        raise ValueError('missing DOS header')
    try:
        header, = struct.unpack_from('<I', data, 0x3C)
        if data[header:header + 4] != b'PE\0\0':
            raise ValueError('missing PE header')
        machine, sections = struct.unpack_from('<HH', data, header + 4)
        optional_size, characteristics = struct.unpack_from('<HH', data, header + 20)
        optional = header + 24
        if optional_size < 112 or not characteristics & 0x2000 or struct.unpack_from('<H', data, optional)[0] != 0x20B:
            raise ValueError('expected PE32+ DLL')
        if machine != 0x8664:
            return machine, False

        # ARM64EC binaries can use the AMD64 machine value and carry CHPE metadata.
        directory = optional + 112 + 10 * 8
        if directory + 8 > optional + optional_size:
            return machine, False
        rva, size = struct.unpack_from('<II', data, directory)
        if not rva or size < 0xD0:
            return machine, False
        for index in range(sections):
            section = optional + optional_size + index * 40
            virtual_size, va, raw_size, raw = struct.unpack_from('<IIII', data, section + 8)
            delta = rva - va
            if 0 <= delta < max(virtual_size, raw_size) and delta + 0xD0 <= raw_size:
                address = raw + delta
                length, = struct.unpack_from('<I', data, address)
                pointer, = struct.unpack_from('<Q', data, address + 0xC8)
                return machine, length >= 0xD0 and pointer != 0
        return machine, False
    except struct.error as error:
        raise ValueError('truncated PE header') from error


def validate_binary(relative, data):
    if relative.endswith('.dll'):
        machine, chpe = pe_machine(data)
        if relative.endswith('/libarm64ecfex.dll'):
            valid = machine == 0xA641 or (machine == 0x8664 and chpe)
        else:
            valid = machine == 0xAA64
    else:
        valid = (len(data) >= 64 and data[:6] == b'\x7fELF\x02\x01' and
                 struct.unpack_from('<HH', data, 16) == (3, 183))
    if not valid:
        raise ValueError(f'{relative}: unexpected binary architecture')


def add_bytes(archive, path, data, mode=0o644):
    entry = tarfile.TarInfo(path)
    entry.size = len(data)
    entry.mode = mode
    archive.addfile(entry, io.BytesIO(data))


def pack(wine, output, version, license_file):
    payload = {}
    for relative in FILES:
        data = (wine / relative).read_bytes()
        validate_binary(relative, data)
        payload[f'files/lib/wine/{relative}'] = data

    profile = {
        'type': 'FEXCore-Linux',
        'versionName': version,
        'versionCode': 1,
        'description': 'DroidDeck FEX Windows translation for glibc Proton (ARM64EC and WOW64)',
        'files': [{'source': path, 'target': '${proton}/' + path} for path in payload],
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        tar = Path(tmp) / 'package.tar'
        compressed = Path(tmp) / 'package.wcp'
        with tarfile.open(tar, 'w', format=tarfile.PAX_FORMAT) as archive:
            add_bytes(archive, 'profile.json', (json.dumps(profile, indent=2) + '\n').encode())
            add_bytes(archive, 'FEX-LICENSE', license_file.read_bytes())
            for path, data in payload.items():
                add_bytes(archive, path, data, 0o755)
        subprocess.run(['zstd', '-q', '-19', '-T0', '-o', str(compressed), str(tar)], check=True)
        compressed.replace(output)


def main():
    parser = argparse.ArgumentParser(description='Package FEX Wine libraries for DroidDeck Components Manager')
    parser.add_argument('wine', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--version', required=True)
    parser.add_argument('--license', required=True, type=Path)
    args = parser.parse_args()
    pack(args.wine, args.output, args.version, args.license)


if __name__ == '__main__':
    main()
