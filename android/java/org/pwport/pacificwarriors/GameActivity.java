package org.pwport.pacificwarriors;

import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.view.Choreographer;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

import java.io.File;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

/** SDL's activity runs the game; on top of it go the buttons, tilt and settings. */
public final class GameActivity extends SDLActivity implements TouchOverlay.Actions, SettingsPanel.Host {
    private Prefs prefs;
    private Music music;
    private TiltSteering tilt;
    private TouchOverlay overlay;
    private SettingsPanel panel;
    private EditorPanel editorPanel;
    private ContinuePanel continuePanel;
    private Toast toast;
    private int steeringWas;
    private final Runnable lockHere = () -> setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);

    /** frame timing at the top of the screen, when the settings ask for it */
    private TextView numbers;
    private final Runnable readNumbers = new Runnable() {
        @Override
        public void run() {
            if (numbers == null) return;
            numbers.setText(Native.perf() + heat());
            numbers.postDelayed(this, 1000);
        }
    };

    /** a hot phone slows itself down, so the numbers say how hot it thinks it is */
    private String heat() {
        if (Build.VERSION.SDK_INT < 29) return "";
        int level = ((PowerManager) getSystemService(POWER_SERVICE)).getCurrentThermalStatus();
        String[] names = {"normal", "warm", "hot", "very hot", "critical", "emergency", "shutting down"};
        return "\nheat: " + (level >= 0 && level < names.length ? names[level] : String.valueOf(level));
    }

    /* ---- the screen's refresh rate: held steady, since each change can show as a hitch.
     * Left alone, Android runs a game at 60 Hz and moves between rates with touches. ---- */
    @SuppressWarnings("deprecation")
    private void holdRefreshRate() {
        if (prefs == null) return;
        float rate = 60;
        if (prefs.fastScreen())
            for (Display.Mode mode : getWindowManager().getDefaultDisplay().getSupportedModes())
                rate = Math.max(rate, mode.getRefreshRate());
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.preferredRefreshRate = rate;
        getWindow().setAttributes(attrs);
        if (Build.VERSION.SDK_INT >= 35) getWindow().setFrameRateBoostOnTouchEnabled(prefs.fastScreen());
        if (Build.VERSION.SDK_INT >= 30 && mSurface != null) {
            Surface surface = mSurface.getHolder().getSurface();
            if (surface != null && surface.isValid())
                surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        }
    }

    private void showNumbers(boolean on) {
        if (on == (numbers != null)) return;
        if (!on) {
            numbers.removeCallbacks(readNumbers);
            mLayout.removeView(numbers);
            numbers = null;
            return;
        }
        numbers = new TextView(this);
        numbers.setTextColor(Color.WHITE);
        numbers.setBackgroundColor(0xB0000000);
        numbers.setTextSize(11);
        numbers.setPadding(12, 6, 12, 6);
        RelativeLayout.LayoutParams at = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        at.addRule(RelativeLayout.CENTER_HORIZONTAL);
        at.topMargin = (int) (40 * getResources().getDisplayMetrics().density);
        mLayout.addView(numbers, at);
        numbers.post(readNumbers);
    }

    /** the display's refreshes, which the game's frames are timed to */
    private final Choreographer.FrameCallback refresh = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            Native.vsync(frameTimeNanos);
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    @Override
    protected String[] getLibraries() {
        return new String[] {"SDL2", "SDL2_ttf", "main"};
    }

    @Override
    protected String[] getArguments() {
        // Runs on the game's thread just before it starts.
        try {
            introOver.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (abandoned) return new String[0];       // SDL_main then returns at once
        Prefs settings = new Prefs(this);
        File trial = new File(getFilesDir(), "gpu-trial");
        if (trial.exists() && trial.delete() && settings.sharpGraphics()) {
            settings.sharpGraphics(false);      // the last start with it never got going
            runOnUiThread(() -> Toast.makeText(this,
                    "Sharp graphics did not start last time, so it is off now. Settings can turn it on again.",
                    Toast.LENGTH_LONG).show());
        }
        return new String[] {GameFiles.game(this).getAbsolutePath(), "pw.exe",
                GameFiles.fonts(this).getAbsolutePath(), GameFiles.log(this).getAbsolutePath(),
                settings.sharpGraphics() ? "gpu" : "soft", trial.getAbsolutePath(), checkpointFile(), discName()};
    }

    /** the name of the disc the app was built from (assets/disc.label) */
    private String discName() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                getAssets().open("disc.label"), StandardCharsets.UTF_8))) {
            String name = r.readLine();
            return name == null ? "" : name;
        } catch (IOException none) {
            return "";
        }
    }

    /* ---- the mission to go back to: the game writes it as each one begins ---- */
    private String checkpointFile() {
        return new File(getFilesDir(), "checkpoint.dat").getAbsolutePath();
    }

    @Override
    public int[] checkpoint() {
        return Native.checkpoint(checkpointFile());
    }

    @Override
    public void continueCheckpoint() {
        dismissContinue();
        closeSettings();
        Native.loadCheckpoint();
    }

    private void offerContinue() {
        int[] saved = checkpoint();
        if (saved == null || saved[0] <= 1) return;      // nothing a new game would not give
        continuePanel = new ContinuePanel(this, saved, this::continueCheckpoint, this::dismissContinue);
        mLayout.addView(continuePanel, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void dismissContinue() {
        if (continuePanel == null) return;
        mLayout.removeView(continuePanel);
        continuePanel = null;
    }

    /* ---- the opening movie: over this screen, with the game's thread held until it is done ---- */
    private IntroMovie intro;
    private final CountDownLatch introOver = new CountDownLatch(1);
    private volatile boolean abandoned;     // closed during the movie: start no game

    private void showIntro(Bundle state) {
        if (state != null || !prefs.intro() || !IntroMovie.bundled(this)) {
            introOver.countDown();
            return;
        }
        intro = new IntroMovie(this, this::endIntro);
        mLayout.addView(intro, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void endIntro() {
        mLayout.removeView(intro);
        intro = null;
        introOver.countDown();
    }

    @Override
    protected void onCreate(Bundle state) {
        try {
            GameFiles.unpackFonts(this);
        } catch (IOException e) {
            Toast.makeText(this, "Fonts: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        music = new Music(this);                // before the game can ask for it
        super.onCreate(state);
        if (mBrokenLibraries) return;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        attrs.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(attrs);

        prefs = new Prefs(this);
        tilt = new TiltSteering(this, prefs);
        steeringWas = prefs.steering();
        overlay = new TouchOverlay(this, prefs, this);
        mLayout.addView(overlay, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showNumbers(prefs.perfNumbers());
        applyOrientation();
        mSurface.getHolder().addCallback(new SurfaceHolder.Callback() {   // also after folding
            @Override public void surfaceCreated(SurfaceHolder h) { holdRefreshRate(); }
            @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int height) { holdRefreshRate(); }
            @Override public void surfaceDestroyed(SurfaceHolder h) {}
        });
        holdRefreshRate();
        offerContinue();
        showIntro(state);                       // last: on top of it all
    }

    /* ---- orientation: phones play in landscape, big screens either way up; with tilt on, hold still ---- */
    private boolean largeScreen() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    @SuppressWarnings("deprecation")
    private void applyOrientation() {
        if (prefs == null) return;
        View decor = getWindow().getDecorView();
        decor.removeCallbacks(lockHere);
        if (largeScreen()) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
            if (prefs.tilt()) decor.postDelayed(lockHere, 1200);
        } else if (!prefs.tilt()) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else {
            int r = getWindowManager().getDefaultDisplay().getRotation();
            setRequestedOrientation(r == Surface.ROTATION_180 || r == Surface.ROTATION_270
                    ? ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        }
    }

    @Override
    public void setOrientationBis(int w, int h, boolean resizable, String hint) {
        runOnUiThread(this::applyOrientation);
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (overlay == null) return;
        overlay.post(overlay::refresh);          // folded, unfolded or turned
        if (editorPanel != null) overlay.post(() -> { if (editorPanel != null) editorPanel.dock(); });
        tilt.center();
        applyOrientation();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        else if (overlay != null) overlay.releaseAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (intro != null) intro.pause(false);
        if (tilt == null) return;
        tilt.start();
        Choreographer.getInstance().removeFrameCallback(refresh);
        Choreographer.getInstance().postFrameCallback(refresh);
        if (panel == null && editorPanel == null) {
            Native.setPaused(false);
            music.suspend(false);
        }
    }

    @Override
    protected void onDestroy() {
        if (intro != null) {                    // SDL waits for the game's thread: let it go
            abandoned = true;
            intro.release();
        }
        introOver.countDown();
        music.release();
        super.onDestroy();
    }

    /** the game's CD player, from the game's thread (jni/pw_android.c) */
    @SuppressWarnings("unused")
    public void music(int command, int a, int b) {
        runOnUiThread(() -> {
            if (command == 1) music.play(a, b);
            else if (command == 2) music.stop();
            else music.volume(a / 1000f);
        });
    }

    @Override
    protected void onPause() {
        if (intro != null) intro.pause(true);
        if (tilt != null) {
            overlay.releaseAll();
            tilt.stop();
            Choreographer.getInstance().removeFrameCallback(refresh);
            Native.setPaused(true);          // the game's clock stops while we are away
        }
        music.suspend(true);
        super.onPause();
    }

    /* ---- Back opens and closes the settings; it is the way in when every button is hidden ---- */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (intro != null && code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN
                && code != KeyEvent.KEYCODE_VOLUME_MUTE) {
            if (e.getAction() == KeyEvent.ACTION_UP) intro.finish();
            return true;
        }
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && overlay != null) {
            if (e.getAction() == KeyEvent.ACTION_UP) {
                if (continuePanel != null) dismissContinue();
                else if (editorPanel != null) finishEditing();
                else if (panel == null) openSettings();
                else closeSettings();
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void openSettings() {
        if (panel != null || editorPanel != null) return;
        dismissContinue();
        overlay.releaseAll();
        Native.setPaused(true);
        music.suspend(true);
        panel = new SettingsPanel(this, prefs, tilt, this);
        mLayout.addView(panel, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    @Override
    public void closeSettings() {
        if (panel == null) return;
        tilt.preview = null;
        mLayout.removeView(panel);
        panel = null;
        overlay.refresh();
        showNumbers(prefs.perfNumbers());
        holdRefreshRate();
        Native.setPaused(false);
        music.suspend(false);
        if (!prefs.shown("gear")) tell("Settings: swipe back, or tap with three fingers", Toast.LENGTH_LONG);
    }

    /* ---- rearranging the controls: the game stays paused; Done goes back to the settings ---- */
    @Override
    public void editControls() {
        if (panel == null) return;
        tilt.preview = null;
        mLayout.removeView(panel);
        panel = null;
        editorPanel = new EditorPanel(this, overlay, this::finishEditing);
        overlay.edit(editorPanel);
        mLayout.addView(editorPanel);
        editorPanel.dock();
    }

    private void finishEditing() {
        if (editorPanel == null) return;
        overlay.endEdit();
        mLayout.removeView(editorPanel);
        editorPanel = null;
        openSettings();
    }

    @Override
    public void settingsChanged() {
        overlay.refresh();
        if (prefs.steering() != steeringWas) {
            steeringWas = prefs.steering();
            tilt.center();
            applyOrientation();
        }
    }

    @Override
    public void closeGame() {
        new File(getFilesDir(), "gpu-trial").delete();      // closed on purpose
        finishAndRemoveTask();
        // at once: SDL's own shutdown would wait for a game that is paused
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    @Override
    public void recenter(boolean announce) {
        if (!prefs.tilt()) return;
        tilt.center();
        if (announce) tell("Tilt centered", Toast.LENGTH_SHORT);
    }

    private void tell(String text, int length) {
        if (toast != null) toast.cancel();
        toast = Toast.makeText(this, text, length);
        toast.show();
    }
}
