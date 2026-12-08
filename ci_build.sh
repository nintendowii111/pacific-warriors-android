#!/bin/sh
# Build from the disc image a person attached: .cue and .bin, or .iso, or .bin.
# usage: ci_build.sh <folder holding those files> <work dir>
# The ANDROID_* variables of build_apk.sh must be set.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
F=$(cd "$1" && pwd)
DISC=
for kind in '*.cue' '*.iso' '*.bin'; do                 # the first kind present wins
    found=$(find "$F" -maxdepth 1 -type f -iname "$kind")
    [ -n "$found" ] || continue
    [ "$(printf '%s\n' "$found" | wc -l)" = 1 ] || { echo "more than one $kind: attach one disc only" >&2; exit 1; }
    DISC=$found
    break
done
[ -n "$DISC" ] || { echo "no disc image: attach your .cue and .bin (or a .iso)" >&2; exit 1; }
PW_KEYSTORE="$F/signing.keystore" sh "$HERE/build_apk.sh" "$DISC" "$2"
