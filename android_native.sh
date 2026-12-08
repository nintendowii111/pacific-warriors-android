#!/bin/sh
# usage: android_native.sh <port_tools> <gen dir> <pcrecomp> <SDL> <SDL_ttf> <ndk> <out dir>
set -eu
HERE=$1 GEN=$2 PCR=$3 SDL=$4 TTF=$5 NDK=$6 OUT=$7
J=$OUT/jni
mkdir -p "$J/host" "$J/inc/SDL2"
cp "$HERE/android/jni/Android.mk" "$HERE/android/jni/Application.mk" "$J/"
cp "$HERE/android/jni/pw_android.c" "$HERE/pw_core.c" "$HERE/pw_core.h" "$HERE/pw_gles.c" "$HERE/pw_gles.h" "$J/host/"
ln -sfn "$GEN" "$J/gen"; ln -sfn "$PCR" "$J/pcrecomp"; ln -sfn "$SDL" "$J/SDL"; ln -sfn "$TTF" "$J/SDL_ttf"
for h in "$SDL"/include/*.h "$TTF"/SDL_ttf.h; do ln -sfn "$h" "$J/inc/SDL2/$(basename "$h")"; done
"$NDK/ndk-build" -C "$OUT" -j"$(nproc)" NDK_PROJECT_PATH="$OUT"
