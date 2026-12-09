# Pacific Warriors on Android

A fan-made port of the Windows game *Beyond Pearl Harbor: Pacific Warriors* to
native Android. Not affiliated with or endorsed by the game's developers,
publishers or rights holders.

**There is no game here.** This is the code that turns your own disc into an
app. No program, data, music, movie or artwork from the game is included.

**Do not share the APK you build.** It contains the whole game. Never put it, or
your disc image, anywhere public.

![Pacific Warriors on Android](./s-l640.jpg)

![Pacific Warriors on Android](./Screenshot_20261209-065104.png)

## Build it on GitHub (nothing to install)

You need an image of your own disc:

| What you attach | What you get |
|---|---|
| `.cue` and `.bin` | the full game, with music (**recommended**) |
| `.iso` | the game without music: an `.iso` cannot hold the audio tracks |

The `.bin` must be **one** file holding every track. You do not need to install
the game, and nothing else has to be gathered.

1. **[Make your private copy](../../generate)** (or *Use this template*, *Create
   a new repository*). **Choose Private.** Do not use Fork: a fork of a public
   repository is public.
2. In your new copy, create a new release and then **[add your disc](../../releases/new?tag=files)**: drag the
   `.cue` and `.bin` into the attachments box, wait until both have uploaded,
   and press **Publish release**.
3. Wait. The build starts by itself; the **Actions** tab shows it.
4. When it has a green tick, open the release again on your phone (signed in to
   GitHub), download `PacificWarriors.apk` and open it. Android will ask you to
   allow installing from your browser.

A `signing.keystore` also appears in the release. Leave it: later builds use it,
so they install over the app without losing your progress.

If a build fails, open the red run: the last lines say why. To try again, use
**Actions**, **Build the app**, **Run workflow**.

## What it does

- Touch joystick, arrow keys or tilt steering; buttons can be moved, resized and hidden
- Sharp graphics on the phone's GPU, at a steady 30 frames per second
- A checkpoint at the start of each mission
- Soundtrack, Game Over music and the intro movie
- Handles folding and unfolding on foldables

Single player only. Needs a 64-bit ARM device with Android 9 or later. It has
had limited testing, on one phone.

## Which discs work

The translation fits **one exact build of the game program**, which the build
takes from your disc's installer and checks:

    size     671744 bytes
    SHA-256  61950f47044ee18eee6c699f0e7d66f75e490a935cb12217e0295a89979da6d7

It has been tried with one disc. Other releases of the game may differ, and the
build will say so.

The program still checks for its CD: the app shows it a CD drive holding a disc
with the name read from your image.

## Build on your own computer instead (Linux)

Needs JDK 17 or later, Python 3 with `capstone` and `pefile`, `git`, `zip`,
`ffmpeg`, the Liberation fonts (`fonts-liberation` on Debian and Ubuntu), and
from Google: Android NDK r27d, build-tools 35.0.1 and platform 35.

    export ANDROID_NDK=/path/to/android-ndk-r27d
    export ANDROID_BUILD_TOOLS=/path/to/build-tools/35.0.1
    export ANDROID_JAR=/path/to/platforms/android-35/android.jar
    sh build_apk.sh /path/to/your/disc.cue ~/pw-build

The app is written to `~/pw-build/PacificWarriors.apk`. The first build
downloads pcrecomp and SDL from GitHub. `PW_MUSIC` (a folder of `track02.mp3`
to `track07.mp3`) replaces the disc's music.

Your signing key is made on the first build, in
`~/.pacificwarriors-signing.keystore`. Back it up and do not publish it: without
it you cannot update the installed app without uninstalling it first.

## Layout

| Path | What it is |
|---|---|
| `unpack_disc.py` | takes the game, its program and its music from your disc image |
| `run_lift.py` | translates the program to C |
| `pcrecomp-pw.patch` | fixes to pcrecomp's Windows stand-ins |
| `pw_core.c` | frame pacing, controls, music, checkpoints and other hooks into the game |
| `pw_gles.c` | the GPU renderer |
| `android/` | the app: Java, the native entry point, the icon |
| `.github/workflows/build.yml`, `ci_build.sh` | the build on GitHub |

## Licence

MIT for the code here (see `LICENSE` and `THIRD_PARTY.md`). The game belongs to
its owners.
