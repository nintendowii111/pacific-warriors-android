package org.pwport.pacificwarriors;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.Log;

import java.io.File;

/**
 * The CD player the game thinks it has: one file per audio track, in the app's
 * "music" folder as track02.*, track03.*, ... Everything here runs on the UI
 * thread.
 */
final class Music {
    static final int FIRST = 2, LAST = 7;

    private final Context context;
    private MediaPlayer player;
    private int wanted, end;          // the track the game asked for (0: none), and where to stop
    private float volume = 1;
    private boolean suspended;

    Music(Context c) { context = c; }

    static File folder(Context c) { return new File(c.getFilesDir(), "music"); }

    static File find(Context c, int track) {
        File[] files = folder(c).listFiles();
        String stem = (track < 10 ? "track0" : "track") + track + ".";
        if (files != null)
            for (File f : files) if (f.getName().startsWith(stem)) return f;
        return null;
    }

    void play(int first, int last) {
        release();
        wanted = first;
        end = last;
        start();
    }

    void stop() {
        release();
        wanted = 0;
    }

    void volume(float v) {
        volume = v;
        if (player != null) player.setVolume(v, v);
    }

    /** The app left the screen or the settings are open; or came back. */
    void suspend(boolean on) {
        suspended = on;
        if (on) {
            if (player != null && player.isPlaying()) player.pause();
        } else if (player != null) {
            player.start();
        } else if (wanted != 0) {
            start();                  // its file may have been added meanwhile
        }
    }

    private void start() {
        File file = find(context, wanted);
        if (file == null) return;     // no "finished" either: the game would only ask again
        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            p.setDataSource(file.getAbsolutePath());
            p.setVolume(volume, volume);
            p.setOnCompletionListener(done -> next());
            p.setOnErrorListener((bad, what, extra) -> {
                Log.w("PacificWarriors", "music " + file.getName() + ": " + what + "/" + extra);
                release();
                return true;
            });
            p.prepare();
            player = p;
            if (!suspended) p.start();
        } catch (Exception e) {
            Log.w("PacificWarriors", "music " + file.getName() + ": " + e);
            p.release();
        }
    }

    private void next() {
        release();
        if (end != 0 && wanted + 1 < end) {
            wanted++;
            start();
        } else {
            wanted = 0;
            Native.musicOver();
        }
    }

    void release() {
        if (player != null) player.release();
        player = null;
    }
}
