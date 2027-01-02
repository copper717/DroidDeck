import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

PATCHES = Path(__file__).resolve().parents[1] / 'fex/patches'
PATCH = PATCHES / '0068-DiskCache-preserve-the-header-in-memory-cache.patch'

HARNESS = r"""
#include <algorithm>
#include <array>
#include <cassert>
#include <cstdint>
#include <cstring>
#include <memory>
#include <vector>

namespace fextl {
using std::vector;
using std::make_shared;
}

struct BlobFixedHeader {
    uint32_t GuestSize, HostSize;
    uint64_t GuestHash[2];
};

void check(size_t pageCount, size_t payloadSize) {
    std::vector<uint64_t> GuestPages(pageCount, 0xABCDEF00);
    const BlobFixedHeader expected{128, static_cast<uint32_t>(payloadSize), {1, 2}};
    const uint32_t EntrySizeWithoutGuestCode = sizeof(expected) + payloadSize;
    struct { std::vector<uint8_t> Blob; } HitData;
    // A guard tail makes the old out-of-bounds copy deterministically fail the byte comparison.
    HitData.Blob.resize(pageCount * sizeof(uint64_t) + EntrySizeWithoutGuestCode + sizeof(expected), 0xCD);
    std::memcpy(HitData.Blob.data() + pageCount * sizeof(uint64_t), &expected, sizeof(expected));
    auto payload = HitData.Blob.begin() + pageCount * sizeof(uint64_t) + sizeof(expected);
    std::fill(payload, payload + payloadSize, 0xAB);

@OFFSET@
    BlobFixedHeader Header{};
    memcpy(&Header, HitData.Blob.data() + BlobOffset, sizeof(Header));
@ADVANCE@
@ALLOCATE@
@COPY@
    assert(NewBlobRef->size() == EntrySizeWithoutGuestCode);
    assert(std::memcmp(NewBlobRef->data(), &expected, sizeof(expected)) == 0);
    for (size_t i = sizeof(expected); i < NewBlobRef->size(); i++) assert((*NewBlobRef)[i] == 0xAB);
    assert(BlobOffset == pageCount * sizeof(uint64_t) + sizeof(expected));
}

int main() {
    for (auto pages : {0, 1, 3, 32}) {
        for (auto payload : {0, 1, 64, 4096}) check(pages, payload);
    }
}
"""


@unittest.skipUnless(shutil.which('g++'), 'needs a C++ compiler')
class DiskCacheLRUTest(unittest.TestCase):
    def test_cached_blob_retains_its_header_and_payload(self):
        lines = [line[1:] for line in PATCH.read_text().splitlines()
                 if line.startswith((' ', '+')) and not line.startswith('+++')]
        offset = next(i for i, line in enumerate(lines) if 'const uint32_t CacheBlobOffset =' in line)
        replacements = {
            '@OFFSET@': '\n'.join(lines[offset:offset + 2]),
            '@ADVANCE@': next(line for line in lines if 'BlobOffset += sizeof(Header);' in line),
            '@ALLOCATE@': next(line for line in lines if 'auto NewBlobRef =' in line),
            '@COPY@': next(line for line in lines if 'memcpy(NewBlobRef->data()' in line),
        }
        source = HARNESS
        for key, value in replacements.items():
            source = source.replace(key, value)
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / 'lru.cpp'
            binary = file.with_suffix('')
            file.write_text(source)
            subprocess.run(['g++', '-std=c++20', '-Wall', '-Wextra', '-Werror',
                            str(file), '-o', str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == '__main__':
    unittest.main()
