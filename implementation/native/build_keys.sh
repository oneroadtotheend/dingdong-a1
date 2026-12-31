#!/bin/bash
set -euo pipefail
A1_NDK_ROOT=${A1_NDK_ROOT:-$HOME/.buildozer/android/platform/android-ndk-r28c}
A1_SOURCE_DIR=$(cd "$(dirname "$0")" && pwd)
"$A1_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi21-clang" \
  -O2 -fPIE -pie -Wl,--hash-style=both "$A1_SOURCE_DIR/a1_keys.c" -o "${1:-/tmp/a1keys}"
# Uses only functions available on the tested Android 4.4 firmware.
