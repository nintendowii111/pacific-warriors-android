package org.pwport.pacificwarriors;

import android.content.Context;
import android.content.SharedPreferences;

/** The control settings. The two tilt "invert" switches are kept per screen
 *  (a foldable's outer and inner screens may disagree with the motion sensor
 *  differently); everything else is shared. */
final class Prefs {
    private final SharedPreferences p;
    private final Context context;

    Prefs(Context c) {
        context = c;
        p = c.getSharedPreferences("controls", Context.MODE_PRIVATE);
    }

    private String screen() {
        return context.getResources().getConfiguration().smallestScreenWidthDp >= 600 ? "_large" : "_phone";
    }

    static final int TILT = 0, STICK = 1, KEYS = 2;

    /** how the plane is steered; the joystick unless chosen otherwise (before 1.2 there was only a tilt on/off) */
    int steering() {
        return p.getInt("steering", !p.contains("tilt") ? STICK : p.getBoolean("tilt", true) ? TILT : KEYS);
    }
    void steering(int v) { p.edit().putInt("steering", v).apply(); }
    boolean tilt() { return steering() == TILT; }

    int stickSensitivity() { return p.getInt("stickSens", 100); }     // percent
    int stickDeadZone() { return p.getInt("stickDead", 8); }          // percent
    int stickSoftness() { return p.getInt("stickSoft", 25); }         // percent
    boolean stickFloating() { return p.getBoolean("stickFloat", false); }
    void stickFloating(boolean v) { p.edit().putBoolean("stickFloat", v).apply(); }
    boolean stickInvertTurn() { return p.getBoolean("stickInvertTurn", false); }
    void stickInvertTurn(boolean v) { p.edit().putBoolean("stickInvertTurn", v).apply(); }
    boolean stickInvertPitch() { return p.getBoolean("stickInvertPitch", false); }
    void stickInvertPitch(boolean v) { p.edit().putBoolean("stickInvertPitch", v).apply(); }

    // 1.2 had sliders for the steering control; still honoured until it is reset
    int padSize() { return p.getInt("padSize", 100); }                // percent
    int padRight() { return p.getInt("padRight" + screen(), 0); }
    int padUp() { return p.getInt("padUp" + screen(), 0); }

    // where the player put each control and how big, per shape of screen
    float placeX(String shape, String id) { return p.getFloat("x_" + shape + id, -1); }
    float placeY(String shape, String id) { return p.getFloat("y_" + shape + id, -1); }
    int scale(String shape, String id) { return p.getInt("z_" + shape + id, 100); }     // percent
    void place(String shape, String id, float x, float y) {
        p.edit().putFloat("x_" + shape + id, x).putFloat("y_" + shape + id, y).apply();
    }
    void scale(String shape, String id, int percent) { p.edit().putInt("z_" + shape + id, percent).apply(); }
    int spread(String shape) { return p.getInt("g_" + shape, 0); }      // arrow keys: percent of a key
    void spread(String shape, int percent) { p.edit().putInt("g_" + shape, percent).apply(); }
    void unplace(String shape, String id) {
        SharedPreferences.Editor e = p.edit().remove("x_" + shape + id).remove("y_" + shape + id).remove("z_" + shape + id);
        if (id.equals("dpad")) e.remove("g_" + shape);
        if (id.equals("dpad") || id.equals("stick"))
            e.remove("padSize").remove("padRight" + screen()).remove("padUp" + screen());
        e.apply();
    }
    int turnSensitivity() { return p.getInt("turnSens", 100); }       // percent
    int pitchSensitivity() { return p.getInt("pitchSens", 100); }
    int deadZone() { return p.getInt("deadZone", 2); }                // degrees
    int softness() { return p.getInt("softness", 30); }               // percent
    int smoothing() { return p.getInt("smoothing", 20); }             // percent
    int size() { return p.getInt("size", 100); }                      // percent
    int opacity() { return p.getInt("opacity", 55); }                 // percent
    void number(String key, int v) { p.edit().putInt(key, v).apply(); }

    boolean invertTurn() { return p.getBoolean("invertTurn" + screen(), false); }
    void invertTurn(boolean v) { p.edit().putBoolean("invertTurn" + screen(), v).apply(); }
    boolean invertPitch() { return p.getBoolean("invertPitch" + screen(), false); }
    void invertPitch(boolean v) { p.edit().putBoolean("invertPitch" + screen(), v).apply(); }
    boolean centerOnOk() { return p.getBoolean("centerOnOk", true); }
    void centerOnOk(boolean v) { p.edit().putBoolean("centerOnOk", v).apply(); }
    boolean doubleTapCenter() { return p.getBoolean("doubleTap", true); }
    void doubleTapCenter(boolean v) { p.edit().putBoolean("doubleTap", v).apply(); }

    boolean shown(String id) { return p.getBoolean("show_" + id, true); }
    void shown(String id, boolean v) { p.edit().putBoolean("show_" + id, v).apply(); }

    boolean perfNumbers() { return p.getBoolean("perf", false); }
    void perfNumbers(boolean v) { p.edit().putBoolean("perf", v).apply(); }
    boolean fastScreen() { return p.getBoolean("fastScreen", true); }
    void fastScreen(boolean v) { p.edit().putBoolean("fastScreen", v).apply(); }
    boolean intro() { return p.getBoolean("intro", true); }
    void intro(boolean v) { p.edit().putBoolean("intro", v).apply(); }
    boolean sharpGraphics() { return p.getBoolean("gpu", true); }
    void sharpGraphics(boolean v) { p.edit().putBoolean("gpu", v).commit(); }

    void reset() { p.edit().clear().apply(); }
}
