package org.pwport.pacificwarriors;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The game, and maybe its music, when they were built into the app. bundle.list
 * names what is there ("game/..." and "music/trackNN.*"). Only what is missing is
 * unpacked, so an update never replaces saved progress, but can add files an
 * earlier build or import lacked. Plain Java.
 */
final class Bundled {
    interface Source { InputStream open(String path) throws IOException; }
    interface Progress { void copying(String name); }

    private Bundled() {}

    static List<String> list(Source source) {
        List<String> names = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(source.open("bundle.list"), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; )
                if (!line.isEmpty()) names.add(line);
        } catch (IOException none) {
            names.clear();                       // built without anything inside
        }
        return names;
    }

    static boolean hasGame(List<String> list) { return list.contains("game/pw.exe"); }

    static boolean gameThere(File files) { return new File(files, "game/pw.exe").isFile(); }

    /** the file "a/b/c" under root, going by the names already there whatever their case */
    static File at(File root, String path) {
        File here = root;
        for (String part : path.split("/")) {
            File next = new File(here, part);
            if (!next.exists()) {
                String[] names = here.list();
                if (names != null)
                    for (String name : names)
                        if (name.equalsIgnoreCase(part)) { next = new File(here, name); break; }
            }
            here = next;
        }
        return here;
    }

    /** bundled game files that the game already here does not have */
    static List<String> missingGame(List<String> list, File files) {
        List<String> wanted = new ArrayList<>();
        if (gameThere(files))
            for (String entry : list)
                if (entry.startsWith("game/") && !at(new File(files, "game"), entry.substring(5)).isFile())
                    wanted.add(entry);
        return wanted;
    }

    /** bundled tracks to unpack: not given before, and no file of that track here yet */
    static List<String> newMusic(List<String> list, File files) {
        List<String> given = new ArrayList<>(), wanted = new ArrayList<>();
        File marks = new File(files, "music.given");
        if (marks.isFile())
            try (RandomAccessFile r = new RandomAccessFile(marks, "r")) {
                for (String line; (line = r.readLine()) != null; ) given.add(line);
            } catch (IOException ignored) { }
        String[] have = new File(files, "music").list();
        next:
        for (String entry : list) {
            if (!entry.startsWith("music/") || given.contains(entry)) continue;
            String stem = entry.substring(6, entry.lastIndexOf('.') + 1);
            if (have != null) for (String name : have) if (name.startsWith(stem)) continue next;
            wanted.add(entry);
        }
        return wanted;
    }

    /** Safe to call again after being cut off, or from a second screen. */
    static synchronized void unpack(Source source, File files, Progress progress) throws IOException {
        List<String> list = list(source);
        if (!gameThere(files) && hasGame(list)) {
            File temp = new File(files, "game.partial"), game = new File(files, "game");
            delete(temp);
            for (String entry : list)
                if (entry.startsWith("game/"))
                    copy(source, entry, new File(temp, entry.substring(5)), progress);
            delete(game);
            if (!temp.renameTo(game)) throw new IOException("could not finish the copy");
        }
        for (String entry : missingGame(list, files)) {
            File temp = new File(files, "add.partial"), to = at(new File(files, "game"), entry.substring(5));
            copy(source, entry, temp, progress);
            File dir = to.getParentFile();
            if ((!dir.isDirectory() && !dir.mkdirs()) || !temp.renameTo(to))
                throw new IOException("could not add " + entry);
        }
        for (String entry : newMusic(list, files)) {
            File temp = new File(files, "music/partial");
            copy(source, entry, temp, progress);
            if (!temp.renameTo(new File(files, entry))) throw new IOException("could not keep " + entry);
            try (OutputStream o = new FileOutputStream(new File(files, "music.given"), true)) {
                o.write((entry + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private static void copy(Source source, String entry, File to, Progress progress) throws IOException {
        File dir = to.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir.getName());
        progress.copying(entry.substring(entry.lastIndexOf('/') + 1));
        try (InputStream in = source.open(entry); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        }
    }

    private static void delete(File f) {
        File[] inside = f.listFiles();
        if (inside != null) for (File child : inside) delete(child);
        f.delete();
    }
}
