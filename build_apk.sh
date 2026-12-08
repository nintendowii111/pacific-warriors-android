#!/bin/sh
# Build the Android app.
# usage: build_apk.sh <your disc image: .cue, .iso or .bin> <work dir>
#
# needs: JDK 17+, python3 with capstone and pefile, ffmpeg, fonts-liberation,
#        git, zip, and from dl.google.com:
#   ANDROID_NDK          the unpacked NDK (r27d)
#   ANDROID_BUILD_TOOLS  the unpacked build-tools (35.0.1)
#   ANDROID_JAR          platform 35's android.jar
# The game, its program and (from a .cue) its music all come from the disc.
# optional: PW_MUSIC (a folder of track02.* ... track07.*) replaces the music.
# optional: PW_KEYSTORE (signing key; made on first use, by default in your home
#   folder). Keep it and keep it private: Android only installs an update over the
#   app if it is signed with the same key.
# The app that comes out contains the game: do not publish it.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
DISC=$(realpath "$1"); mkdir -p "$2"; W=$(cd "$2" && pwd)
: "${ANDROID_NDK:?}" "${ANDROID_BUILD_TOOLS:?}" "${ANDROID_JAR:?}"
KEY=${PW_KEYSTORE:-$HOME/.pacificwarriors-signing.keystore}
BT=$ANDROID_BUILD_TOOLS
# everything from the disc: the game, its program, its name and its music
python3 -I "$HERE/unpack_disc.py" "$DISC" "$W/disc"
EXE=$W/disc/pw.exe; GAME=$W/disc/game
# the translation and the hooks into it fit one build of the program
echo "61950f47044ee18eee6c699f0e7d66f75e490a935cb12217e0295a89979da6d7  $EXE" | sha256sum -c --quiet ||
    { echo "this disc has a different game program from the one the port was made for" >&2; exit 1; }

# 1. the game, translated to C (skipped if already there)
PCR=${PW_PCRECOMP:-$W/pcrecomp}
GEN=${PW_GEN:-$W/gen}
if [ ! -d "$PCR" ]; then
    git clone -q https://github.com/sp00nznet/pcrecomp.git "$PCR"
    git -C "$PCR" checkout -q e3a44f078d57ca2b62117ee62b17a9532501186a
    git -C "$PCR" apply "$HERE/pcrecomp-pw.patch"
fi
if [ ! -f "$GEN/recomp_dispatch.c" ]; then
    cp "$EXE" "$W/pw.exe"; cd "$W"; T=$PCR/tools
    python3 -I -c "import sys; sys.path[:0]=['$T/disasm','$T/pe']; sys.argv=['disasm32','pw.exe','--full','--tail-jumps','-o','functions.json']; import disasm32; disasm32.main()"
    python3 -I "$HERE/run_lift.py" "$T" pw.exe functions.json "$GEN"
fi

# 2. SDL
SDL=${PW_SDL:-$W/SDL}; TTF=${PW_TTF:-$W/SDL_ttf}
[ -d "$SDL" ] || git clone -q --depth 1 -b release-2.32.8 https://github.com/libsdl-org/SDL.git "$SDL"
if [ ! -d "$TTF" ]; then
    git clone -q --depth 1 -b release-2.24.0 https://github.com/libsdl-org/SDL_ttf.git "$TTF"
    git -C "$TTF" submodule update -q --init --depth 1 external/freetype
fi

# 3. native libraries
sh "$HERE/android_native.sh" "$HERE" "$GEN" "$PCR" "$SDL" "$TTF" "$ANDROID_NDK" "$W/native"

# 4. package
A=$W/apk; rm -rf "$A"; mkdir -p "$A/assets/fonts" "$A/assets/licenses" "$A/classes" "$A/dex" "$A/root/lib"
for f in Sans Serif Mono; do cp /usr/share/fonts/truetype/liberation/Liberation$f-*.ttf "$A/assets/fonts/"; done
cp /usr/share/doc/fonts-liberation*/copyright "$A/assets/licenses/liberation-fonts.txt" 2>/dev/null || \
    cp /usr/share/doc/fonts-liberation/copyright "$A/assets/licenses/liberation-fonts.txt"
cp "$SDL/LICENSE.txt" "$A/assets/licenses/SDL.txt"
cp "$TTF/external/freetype/docs/FTL.TXT" "$A/assets/licenses/freetype.txt"
mkdir -p "$A/assets/game"
for f in Bitmaps Configs Fonts Levels Lists PW.Q Pw.dat; do cp -r "$GAME/$f" "$A/assets/game/"; done
cp "$EXE" "$A/assets/game/pw.exe"
cp "$W/disc/disc.label" "$A/assets/"
MUSIC=${PW_MUSIC:-$W/disc/music}
if [ -d "$MUSIC" ]; then mkdir -p "$A/assets/music"; cp "$MUSIC"/track0[2-7].* "$A/assets/music/"; fi
if [ -f "$GAME/pw.avi" ]; then
    # the opening movie (Indeo, which Android cannot play) as H.264
    ffmpeg -v error -y -i "$GAME/pw.avi" -vf scale=640:480:flags=lanczos,format=yuv420p \
        -c:v libx264 -preset slow -crf 20 -c:a aac -b:a 96k -movflags +faststart "$A/assets/intro.mp4"
fi
(cd "$A/assets" && { find game music -type f 2>/dev/null || true; } | LC_ALL=C sort > bundle.list)
"$BT/aapt2" compile --dir "$HERE/android/res" -o "$A/res.zip"
# its own app ID, so it installs beside any other build of the port
"$BT/aapt2" link -0 mp4 --rename-manifest-package org.pwport.pacificwarriors.disc -o "$A/unaligned.apk" -I "$ANDROID_JAR" --manifest "$HERE/android/AndroidManifest.xml" -A "$A/assets" "$A/res.zip"
javac -nowarn -source 8 -target 8 -bootclasspath "$ANDROID_JAR:$BT/core-lambda-stubs.jar" -d "$A/classes" \
    "$SDL"/android-project/app/src/main/java/org/libsdl/app/*.java "$HERE"/android/java/org/pwport/pacificwarriors/*.java
"$BT/d8" --release --min-api 28 --lib "$ANDROID_JAR" --output "$A/dex" $(find "$A/classes" -name '*.class')
cp -r "$W/native/libs/arm64-v8a" "$A/root/lib/"
cp "$A/dex/classes.dex" "$A/root/"
(cd "$A/root" && zip -q -r "$A/unaligned.apk" classes.dex lib)
"$BT/zipalign" -f -p 4 "$A/unaligned.apk" "$A/aligned.apk"
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass pwport -keypass pwport -alias pw \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Pacific Warriors personal build"
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:pwport --key-pass pass:pwport --out "$W/PacificWarriors.apk" "$A/aligned.apk"
"$BT/apksigner" verify "$W/PacificWarriors.apk"
echo "built $W/PacificWarriors.apk"
