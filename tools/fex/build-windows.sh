#!/usr/bin/env bash
set -euo pipefail

repo=$(cd "$(dirname "$0")/../.." && pwd)
out=$(realpath -m "${1:?output directory}")
mkdir -p "$out"

version=$(cat "$repo/tools/fex/patches/release")
source_sha=89de358992ff7d14a789010f320d067866d9697d
[[ "$version" == FEX-2612.1 ]] || { echo "Update the Windows source pin for $version" >&2; exit 1; }
[[ "$(uname -m)" == aarch64 ]] || { echo "An ARM64 Linux build host is required" >&2; exit 1; }

toolchain=llvm-mingw-20261215-ucrt-ubuntu-22.04-aarch64
toolchain_sha=8285046ceb5fb848bcdb8db2bdaef075725453b128ab339f8d4498140dd62eb5
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

curl --fail --location --retry 3 -o "$toolchain.tar.xz" \
  "https://github.com/mstorsjo/llvm-mingw/releases/download/20261215/$toolchain.tar.xz"
printf '%s  %s\n' "$toolchain_sha" "$toolchain.tar.xz" | sha256sum --check
tar -xf "$toolchain.tar.xz"
export PATH="$work/$toolchain/bin:$PATH"
for arch in arm64ec aarch64; do
  "${arch}-w64-mingw32-clang++" --version
done

git clone --depth 1 --branch "$version" --recurse-submodules --shallow-submodules https://github.com/FEX-Emu/FEX.git fex-src
[[ "$(git -C fex-src rev-parse HEAD)" == "$source_sha" ]]
bash "$repo/tools/fex/patches/apply.sh" "$work/fex-src" "$version"
FEX_PATCHED_SOURCE="$work/fex-src" python3 -m unittest discover -s "$repo/tools/tests" -p 'test_fex_lookup_cache_stability.py'

jobs=${FEX_BUILD_JOBS:-2}
stage="$work/install"
for target in arm64ec aarch64; do
  cmake -S fex-src -B "build-$target" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$work/fex-src/Data/CMake/toolchain_mingw.cmake" \
    -DMINGW_TRIPLE="$target-w64-mingw32" \
    -DCMAKE_INSTALL_PREFIX=/usr -DCMAKE_INSTALL_LIBDIR=/usr/lib/wine/aarch64-windows \
    -DENABLE_LTO=OFF -DENABLE_ASSERTIONS=OFF -DENABLE_JEMALLOC_GLIBC_ALLOC=OFF \
    -DBUILD_TESTING=OFF -DTUNE_ARCH=generic -DTUNE_CPU=none -DRANGES_NATIVE=OFF \
    -DENABLE_CCACHE=OFF -DFMT_MODULE=OFF -DCMAKE_CXX_MODULE_STD=OFF -DCMAKE_CXX_SCAN_FOR_MODULES=OFF
  cmake --build "build-$target" --parallel "$jobs"
  DESTDIR="$stage" cmake --install "build-$target"
done

cmake -S fex-src/Source/Windows/UnixLib -B build-unix -G Ninja \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX=/usr \
  -DCMAKE_INSTALL_LIBDIR=/usr/lib/wine/aarch64-unix
cmake --build build-unix --parallel "$jobs"
DESTDIR="$stage" cmake --install build-unix

revision=$(git -C "$repo" rev-parse --short=12 HEAD)
package="$out/DD-FEXCore-${version#FEX-}-dd-$revision-linux.wcp"
python3 "$repo/tools/fex/pack-windows.py" "$stage/usr/lib/wine" "$package" \
  --version "$version-dd-$revision" --license "$work/fex-src/LICENSE"
(cd "$out"; sha256sum "$(basename "$package")" > "$(basename "$package").sha256")
cp "$work/fex-src/LICENSE" "$out/FEX-LICENSE"
{
  printf 'FEX release: %s\nFEX upstream commit: %s\nDroidDeck commit: %s\nLLVM-MinGW: %s\nLLVM-MinGW SHA256: %s\n' \
    "$version" "$source_sha" "$(git -C "$repo" rev-parse HEAD)" "$toolchain" "$toolchain_sha"
  printf 'Patches:\n'
  (cd "$repo"; sha256sum tools/fex/patches/*.patch tools/fex/patches/rpmalloc/*.patch)
} > "$out/fex-build-provenance.txt"
