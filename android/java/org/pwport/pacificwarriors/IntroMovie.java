package org.pwport.pacificwarriors;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.IOException;

/**
 * The game's opening movie (assets/intro.mp4, made from pw.avi by build_apk.sh),
 * laid over the game's own screen: the game starts when it is over, with no
 * change of screen in between. A tap, a button or Back skips it. A TextureView,
 * so that it covers the game's surface like any other view. UI thread only.
 */
final class IntroMovie extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final String MOVIE = "intro.mp4";

    private final TextureView picture;
    private final Runnable whenOver;
    private MediaPlayer player;
    private Surface surface;
    private boolean ready, paused, over;

    static boolean bundled(Context c) {
        try (AssetFileDescriptor movie = c.getAssets().openFd(MOVIE)) {
            return true;
        } catch (IOException none) {
            return false;
        }
    }

    IntroMovie(Context c, Runnable whenOver) {
        super(c);
        this.whenOver = whenOver;
        setBackgroundColor(Color.BLACK);
        picture = new TextureView(c);
        picture.setSurfaceTextureListener(this);
        addView(picture, new LayoutParams(1, 1, Gravity.CENTER));
        TextView hint = new TextView(c);
        hint.setText("Tap to skip");
        hint.setTextColor(0xB0FFFFFF);
        int pad = (int) (20 * c.getResources().getDisplayMetrics().density);
        hint.setPadding(pad, pad, pad, pad);
        addView(hint, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END));
        hint.animate().alpha(0).setStartDelay(4000).setDuration(800);
        setOnClickListener(v -> finish());   // also keeps touches off what is underneath
    }

    /** the movie is 4:3: as large as fits, in the middle (again after folding) */
    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        float unit = Math.min(width / 4f, height / 3f);
        post(() -> {
            LayoutParams size = (LayoutParams) picture.getLayoutParams();
            size.width = Math.max(1, Math.round(4 * unit));
            size.height = Math.max(1, Math.round(3 * unit));
            picture.setLayoutParams(size);
        });
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (over) return;
        surface = new Surface(texture);
        if (player == null) open();
        else player.setSurface(surface);
        play();
    }

    private void open() {
        player = new MediaPlayer();
        try (AssetFileDescriptor movie = getContext().getAssets().openFd(MOVIE)) {
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            player.setDataSource(movie.getFileDescriptor(), movie.getStartOffset(), movie.getLength());
            player.setSurface(surface);
            player.setOnPreparedListener(p -> {
                ready = true;
                play();
            });
            player.setOnCompletionListener(p -> finish());
            player.setOnErrorListener((p, what, extra) -> {
                Log.w("PacificWarriors", "intro: " + what + "/" + extra);
                finish();
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            Log.w("PacificWarriors", "intro: " + e);
            post(this::finish);              // never in the way of the game
        }
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (player != null) player.setSurface(null);
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    private void play() {
        if (ready && !paused && !over && surface != null) player.start();
    }

    /** the app left the screen, or came back */
    void pause(boolean on) {
        paused = on;
        if (!on) play();
        else if (ready && player.isPlaying()) player.pause();
    }

    void finish() {
        if (over) return;
        release();
        whenOver.run();
    }

    void release() {
        over = true;
        ready = false;
        if (player != null) player.release();
        player = null;
    }
}
