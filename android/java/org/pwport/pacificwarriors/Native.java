package org.pwport.pacificwarriors;

/** Implemented in jni/pw_android.c (libmain.so). */
final class Native {
    private Native() {}
    static native void setStick(float x, float y);
    static native void setPaused(boolean paused);
    static native void setPictureTop(int y);
    static native void vsync(long frameTimeNanos);
    static native void musicOver();
    static native boolean flying();
    /** the last five seconds of frame timing, two lines */
    static native String perf();
    /** {level, score, lives, fresh} of the mission saved in that file, or null */
    static native int[] checkpoint(String path);
    /** start that mission again, as soon as the game is in its menu or a mission */
    static native void loadCheckpoint();
}
