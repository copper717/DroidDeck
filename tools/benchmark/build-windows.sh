#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
out=${1:-"$root/app/src/main/assets/linuxfs/usr/local/lib/droiddeck-benchmark/fixed_work.exe"}
mkdir -p "$(dirname "$out")"
obj=$(mktemp -d)
trap 'rm -rf "$obj"' EXIT
x86_64-w64-mingw32-gcc -std=c11 -O2 -march=x86-64 -mtune=generic -Wall -Wextra -Werror \
    -c "$root/tools/benchmark/fixed_work.c" -o "$obj/fixed_work.o"
x86_64-w64-mingw32-g++ -std=c++17 -O2 -march=x86-64 -mtune=generic -Wall -Wextra -Werror \
    -c "$root/tools/benchmark/graphics.cpp" -o "$obj/graphics.o"
x86_64-w64-mingw32-g++ -static -Wl,--no-insert-timestamp "$obj/fixed_work.o" "$obj/graphics.o" -o "$out" -luser32 -ldxguid
x86_64-w64-mingw32-objdump -f "$out" | grep 'file format pei-x86-64'
