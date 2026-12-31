#!/bin/bash
set -eu
NDK=${ANDROID_NDK_HOME:-$HOME/.buildozer/android/platform/android-ndk-r28c}
BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
"$BIN/armv7a-linux-androideabi21-clang" -DNDEBUG -shared -fPIC -O3 -fvisibility=hidden -ffunction-sections -fdata-sections -nostartfiles -Wl,--gc-sections,--hash-style=both,-soname,liba1flac.so -Wl,--no-undefined native/a1flac.c -o lib/armeabi-v7a/liba1flac.so
"$BIN/llvm-readelf" --dyn-symbols lib/armeabi-v7a/liba1flac.so | grep -E 'UND|CastBuffer'
