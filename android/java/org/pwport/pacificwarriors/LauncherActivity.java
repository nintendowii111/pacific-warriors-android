package org.pwport.pacificwarriors;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * First run: unpacks the game if it was built into the app; otherwise asks for
 * your copy of the game folder and brings it into the app's own storage. After
 * that it goes straight to the game.
 */
public final class LauncherActivity extends Activity {
    private static final int PICK = 1;
    private TextView status;
    private Button choose;

    private static final class Doc {
        String id, name;
        boolean folder;
        long size;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        List<String> bundle = Bundled.list(asset());
        boolean unpack = (!GameFiles.imported(this) && Bundled.hasGame(bundle))
                || !Bundled.missingGame(bundle, getFilesDir()).isEmpty()
                || !Bundled.newMusic(bundle, getFilesDir()).isEmpty();
        if (!unpack && GameFiles.imported(this)) {
            play();
            return;
        }
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = (int) (28 * getResources().getDisplayMetrics().density);
        column.setPadding(pad, pad, pad, pad);
        status = new TextView(this);
        status.setTextSize(16);
        status.setText("Pacific Warriors needs your copy of the game.\n\n"
                + "1. Copy your game folder to this phone (for example into Download).\n"
                + "2. Tap the button and choose that folder: the one holding "
                + "the game program, Pw.dat and PW.Q.\n\n"
                + "The files are copied into the app. Your folder is not changed.");
        column.addView(status);
        choose = new Button(this);
        choose.setText("Choose game folder");
        choose.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK));
        column.addView(choose);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
        if (unpack) unpack();
    }

    private Bundled.Source asset() {
        android.content.res.AssetManager assets = getApplicationContext().getAssets();
        return assets::open;
    }

    private void unpack() {
        choose.setVisibility(android.view.View.GONE);
        status.setText("Getting the game ready…");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Bundled.Source source = asset();
        File files = getFilesDir();
        new Thread(() -> {
            try {
                Bundled.unpack(source, files, name -> say("Getting the game ready…\n\n" + name));
                // folding the phone can replace this screen; only the live one goes on
                runOnUiThread(() -> { if (!isDestroyed()) play(); });
            } catch (Exception e) {
                say("That did not work: " + e.getMessage() + "\n\nFree some space, then open the app again.");
            }
        }).start();
    }

    private void play() {
        startActivity(new Intent(this, GameActivity.class));
        finish();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        choose.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say("Looking at the folder…");
        new Thread(() -> {
            try {
                importFolder(tree);
                runOnUiThread(this::play);
            } catch (Exception e) {
                runOnUiThread(() -> {
                    status.setText("That did not work: " + e.getMessage());
                    choose.setEnabled(true);
                });
            }
        }).start();
    }

    private void say(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    private List<Doc> list(Uri tree, String parent) throws IOException {
        List<Doc> docs = new ArrayList<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
        try (Cursor c = getContentResolver().query(children, columns, null, null, null)) {
            if (c == null) throw new IOException("the folder cannot be read");
            while (c.moveToNext()) {
                Doc d = new Doc();
                d.id = c.getString(0);
                d.name = c.getString(1);
                d.folder = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                d.size = c.getLong(3);
                docs.add(d);
            }
        }
        return docs;
    }

    private InputStream open(Uri tree, Doc d) throws IOException {
        InputStream in = getContentResolver().openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id));
        if (in == null) throw new IOException("cannot read " + d.name);
        return in;
    }

    private String sha256(Uri tree, Doc d) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = open(tree, d)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    /** what the game never reads: the Windows programs and wrappers, the intro movie, our notes */
    private static boolean unwanted(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".exe") || n.endsWith(".dll") || n.endsWith(".conf") || n.endsWith(".md")
                || n.endsWith(".avi") || n.endsWith(".apk") || n.equals("port_tools");
    }

    private void importFolder(Uri tree) throws Exception {
        List<Doc> top = list(tree, DocumentsContract.getTreeDocumentId(tree));
        Doc exe = null;
        List<String> names = new ArrayList<>();
        for (Doc d : top) {
            names.add(d.name.toLowerCase(Locale.ROOT));
            if (exe == null && !d.folder && d.size == GameFiles.EXE_SIZE
                    && d.name.toLowerCase(Locale.ROOT).endsWith(".exe") && GameFiles.EXE_SHA256.equals(sha256(tree, d)))
                exe = d;
        }
        for (String need : new String[] {"pw.dat", "pw.q", "bitmaps", "configs", "fonts", "levels", "lists"})
            if (!names.contains(need)) throw new IOException("this folder has no \"" + need + "\". Choose the game folder itself.");
        if (exe == null)
            throw new IOException("the game program is missing, or is a different version "
                    + "from the one this app was built from.");

        File temp = new File(getFilesDir(), "game.partial");
        delete(temp);
        copyFolder(tree, top, temp);
        try (InputStream in = open(tree, exe); OutputStream out = new FileOutputStream(new File(temp, "pw.exe"))) {
            GameFiles.copy(in, out);
        }
        delete(GameFiles.game(this));
        if (!temp.renameTo(GameFiles.game(this))) throw new IOException("could not finish the copy");
    }

    private void copyFolder(Uri tree, List<Doc> docs, File into) throws IOException {
        if (!into.isDirectory() && !into.mkdirs()) throw new IOException("cannot make " + into.getName());
        for (Doc d : docs) {
            if (unwanted(d.name) || d.name.contains("/") || d.name.startsWith(".")) continue;
            File target = new File(into, d.name);
            if (d.folder) {
                copyFolder(tree, list(tree, d.id), target);
            } else {
                say("Copying " + d.name + "…");
                try (InputStream in = open(tree, d); OutputStream out = new FileOutputStream(target)) {
                    GameFiles.copy(in, out);
                }
            }
        }
    }

    private static void delete(File f) {
        File[] inside = f.listFiles();
        if (inside != null) for (File child : inside) delete(child);
        f.delete();
    }
}
