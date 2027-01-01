#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
out=${1:-"$root/app/build/prepared-assets/linuxfs/usr/local/lib/droiddeck-benchmark/fixed_work.exe"}
mkdir -p "$(dirname "$out")"
x86_64-w64-mingw32-gcc -std=c11 -O2 -march=x86-64 -mtune=generic -Wall -Wextra -Werror -static \
    -Wl,--no-insert-timestamp "$root/tools/benchmark/fixed_work.c" -o "$out" -luser32
x86_64-w64-mingw32-objdump -f "$out" | grep 'file format pei-x86-64'
