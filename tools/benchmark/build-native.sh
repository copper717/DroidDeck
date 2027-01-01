#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
out=${1:-"$root/app/src/main/assets/linuxfs/usr/local/lib/droiddeck-benchmark/fixed_work_arm64"}
mkdir -p "$(dirname "$out")"
compiler=aarch64-linux-gnu-gcc
if [ "$(uname -m)" = aarch64 ]; then compiler=cc; fi
"$compiler" -std=c11 -O2 -march=armv8-a -Wall -Wextra -Werror -static -pthread \
    "$root/tools/benchmark/fixed_work.c" -o "$out"
file "$out" | grep -E 'ARM aarch64.*statically linked'
