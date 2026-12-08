package org.pwport.pacificwarriors;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class GameFiles {
    /** SHA-256 of the one program the app's code was translated from */
    static final String EXE_SHA256 = "61950f47044ee18eee6c699f0e7d66f75e490a935cb12217e0295a89979da6d7";
    static final long EXE_SIZE = 671744;

    private GameFiles() {}

    static File game(Context c) { return new File(c.getFilesDir(), "game"); }
    static File fonts(Context c) { return new File(c.getFilesDir(), "fonts"); }
    static boolean imported(Context c) { return new File(game(c), "pw.exe").isFile(); }

    /** where the game's messages go: Android/data/<app>/files/pw-log.txt over USB */
    static File log(Context c) {
        File dir = c.getExternalFilesDir(null);
        return new File(dir != null ? dir : c.getFilesDir(), "pw-log.txt");
    }

    static void unpackFonts(Context c) throws IOException {
        File dir = fonts(c);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
        for (String name : c.getAssets().list("fonts")) {
            File out = new File(dir, name);
            if (out.isFile()) continue;
            try (InputStream in = c.getAssets().open("fonts/" + name); OutputStream o = new FileOutputStream(out)) {
                copy(in, o);
            }
        }
    }

    static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[1 << 16];
        long total = 0;
        for (int n; (n = in.read(buffer)) > 0; total += n) out.write(buffer, 0, n);
        return total;
    }
}
