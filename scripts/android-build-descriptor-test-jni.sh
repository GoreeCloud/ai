#!/usr/bin/env bash
# Build a synthetic test bridge using an existing, caller-selected Android NDK.
set -euo pipefail
[[ "$#" == 3 ]] || { echo "usage: $0 NDK_ROOT OUTPUT_DIR ABI" >&2; exit 2; }
ndk="$(realpath "$1")"
out="$(realpath -m "$2")"
abi="$3"
case "$abi" in
  x86_64) target=x86_64-linux-android ;;
  arm64-v8a) target=aarch64-linux-android ;;
  *) echo 'Unsupported test ABI' >&2; exit 2 ;;
esac
root="$(cd "$(dirname "$0")/.." && pwd)"
[[ "$out" != / && "$out" != "$root" && "$out" != "$root/"* ]]
tool="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
test -x "$tool/${target}30-clang++"
mkdir -p -- "$out"
mkdir -- "$out/$abi"
"$tool/${target}30-clang++" -std=c++17 -O2 -Wall -Wextra -Werror \
  -fvisibility=hidden -shared -static-libstdc++ \
  -Wl,-z,max-page-size=16384,-z,common-page-size=16384,-z,defs \
  -I "$root/tools/qualification" \
  "$root/android/app/src/androidTest/native/model_descriptor_handoff.cpp" \
  -o "$out/$abi/libgc_descriptor_fixture.so"
"$tool/llvm-readelf" -lW "$out/$abi/libgc_descriptor_fixture.so" | awk '
  $1 == "LOAD" { seen++; if ($NF != "0x4000") bad = 1 }
  END { if (!seen || bad) exit 1 }
'
