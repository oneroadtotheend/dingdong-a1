#!/bin/sh
set -eu
A1_PLATFORM_LIB_DIR=${1:?Provide directory containing the A1 platform library}
A1_OUTPUT_LIB=${2:?Provide output .so path}
A1_JAVA_INCLUDE=${A1_JAVA_INCLUDE:-/usr/lib/jvm/java-17-openjdk-amd64/include}
A1_CC=${A1_CC:-arm-linux-gnueabihf-gcc}
A1_SOURCE_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
"$A1_CC" -shared -fPIC -marm -O2 -nostdlib -ffreestanding -fno-tree-loop-distribute-patterns -Wl,--no-undefined -fno-stack-protector \
  -Wl,--hash-style=both -Wl,-soname,liba1vad.so \
  -I"$A1_JAVA_INCLUDE" -I"$A1_JAVA_INCLUDE/linux" \
  "$A1_SOURCE_DIR/a1vad.c" "$A1_SOURCE_DIR/a1echo.c" -L"$A1_PLATFORM_LIB_DIR" \
  -lwebrtc_audio_preprocessing -o "$A1_OUTPUT_LIB"
