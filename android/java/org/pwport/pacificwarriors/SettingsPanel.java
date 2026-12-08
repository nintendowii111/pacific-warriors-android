package org.pwport.pacificwarriors;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** The settings sheet, over the (paused) game. Changes apply as they are made. */
final class SettingsPanel extends FrameLayout {
    interface Host {
        void closeSettings();
        void settingsChanged();
        void closeGame();
        void editControls();
        /** {level, score, lives, fresh}, or null when there is none */
        int[] checkpoint();
        void continueCheckpoint();
    }

    /** a square with a dot showing where the tilt would put the stick */
    private static final class StickView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float x, y;

        StickView(Context c) { super(c); }

        void set(float x, float y) { this.x = x; this.y = y; invalidate(); }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f - 4;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3);
            paint.setColor(Color.GRAY);
            c.drawRect(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r, paint);
            c.drawLine(w / 2 - r, h / 2, w / 2 + r, h / 2, paint);
            c.drawLine(w / 2, h / 2 - r, w / 2, h / 2 + r, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(240, 190, 80));
            c.drawCircle(w / 2 + x * r, h / 2 + y * r, r * 0.09f, paint);
        }
    }

    private final Activity activity;
    private final Prefs prefs;
    private final TiltSteering tilt;
    private final Host host;
    private final float dp;
    private LinearLayout list;

    SettingsPanel(Activity a, Prefs prefs, TiltSteering tilt, Host host) {
        super(a);
        this.activity = a;
        this.prefs = prefs;
        this.tilt = tilt;
        this.host = host;
        dp = a.getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.argb(110, 0, 0, 0));
        setOnClickListener(v -> host.closeSettings());   // a tap beside the sheet closes it
        build(0);
    }

    private void build(int scrollTo) {
        removeAllViews();
        ScrollView scroll = new ScrollView(activity);
        scroll.setBackgroundColor(Color.argb(245, 24, 27, 33));
        scroll.setClickable(true);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * dp);
        list.setPadding(pad, pad, pad, pad * 3);
        scroll.addView(list);
        int width = (int) Math.min(420 * dp, getResources().getDisplayMetrics().widthPixels * 0.8f);
        addView(scroll, new LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

        button("Resume game", host::closeSettings);
        button("Move and resize controls", host::editControls);
        int[] saved = host.checkpoint();
        if (saved != null)
            button("Restart " + ContinuePanel.missionName(saved[0]).toLowerCase(Locale.ROOT), host::continueCheckpoint);
        note("The game is paused while this is open. Hold BACK to leave a mission: there is no confirmation.");

        title("Steering");
        RadioGroup choice = new RadioGroup(activity);
        String[] ways = {"Tilt the device", "On-screen joystick (default)", "Arrow keys"};
        for (int i = 0; i < ways.length; i++) {
            RadioButton b = new RadioButton(activity);
            b.setId(i + 1);
            b.setText(ways[i]);
            b.setTextColor(Color.WHITE);
            choice.addView(b);
        }
        choice.check(prefs.steering() + 1);
        choice.setOnCheckedChangeListener((group, id) -> {
            prefs.steering(id - 1);
            host.settingsChanged();
            int at = scroll.getScrollY();
            post(() -> build(at));                   // other settings go with each choice
        });
        list.addView(choice);
        tilt.preview = null;
        if (prefs.steering() == Prefs.TILT) tiltSettings();
        else if (prefs.steering() == Prefs.STICK) stickSettings();
        else note("Up, left, down and right, laid out as on a keyboard. Slide your thumb from key to key; "
                + "the empty corners beside Up steer diagonally. To space them further apart, use \"Move and "
                + "resize controls\" and tap the arrows.");

        title("Picture");
        toggle("Sharp graphics", prefs.sharpGraphics(), prefs::sharpGraphics);
        note("On: the phone's graphics chip draws the game as sharp as the screen shows it, with smoothed edges. Off: the "
                + "original 640×480 look; try this if the picture is wrong or the app crashes. A change "
                + "applies the next time the game starts.");
        button("Close the game now (then reopen it)", host::closeGame);
        toggle("Fast screen refresh (120 Hz)", prefs.fastScreen(), prefs::fastScreen);
        note("Holds the screen at one rate while you play. On uses more battery; off holds 60 Hz. "
                + "If one stutters, try the other.");
        toggle("Intro movie at start", prefs.intro(), prefs::intro);
        note("The game's opening film, when the game starts fresh. Tap to skip it.");
        toggle("Show performance numbers", prefs.perfNumbers(), prefs::perfNumbers);
        note("Frame timing at the top of the screen, covering the last minute of flying. Right after the game "
                + "stutters, a screenshot of it shows where the time went.");

        title("On-screen buttons");
        note("\"Move and resize controls\", at the top, places and sizes each one. These apply to all of them:");
        slider("Size", "size", 60, 140, prefs.size(), v -> v + "%");
        slider("Opacity", "opacity", 10, 100, prefs.opacity(), v -> v + "%");
        button("Hide all", () -> showAll(false, scroll.getScrollY()));
        button("Show all", () -> showAll(true, scroll.getScrollY()));
        for (String[] b : ControlLayout.ALL) {
            CheckBox box = new CheckBox(activity);
            box.setText(b[1]);
            box.setTextColor(Color.WHITE);
            box.setChecked(prefs.shown(b[0]));
            box.setOnCheckedChangeListener((v, on) -> {
                prefs.shown(b[0], on);
                host.settingsChanged();
            });
            list.addView(box);
        }
        note("Menus are worked with the arrow keys or joystick, OK and Back; tilting does not move them.\n\n"
                + "With the gear hidden, open this again with the Back gesture or button, "
                + "or by tapping empty screen with three fingers.");
        button("Reset everything to defaults", () -> {
            prefs.reset();
            host.settingsChanged();
            build(0);
        });
        if (scrollTo > 0) scroll.post(() -> scroll.scrollTo(0, scrollTo));
    }

    private void tiltSettings() {
        if (!tilt.available()) note("This device has no motion sensor.");
        StickView stick = new StickView(activity);
        list.addView(stick, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (130 * dp)));
        tilt.preview = stick::set;
        note("The dot shows what the plane is being told. Hold the device how you like to play, then:");
        button("Center now", tilt::center);
        slider("Left / right sensitivity", "turnSens", 25, 300, prefs.turnSensitivity(),
                v -> v + "%  (full turn at " + Math.round(3000f / v) + "°)");
        slider("Up / down sensitivity", "pitchSens", 25, 300, prefs.pitchSensitivity(),
                v -> v + "%  (full at " + Math.round(2500f / v) + "°)");
        slider("Dead zone", "deadZone", 0, 10, prefs.deadZone(), v -> v + "°");
        slider("Gentle center", "softness", 0, 100, prefs.softness(), v -> v + "%");
        slider("Smoothing", "smoothing", 0, 90, prefs.smoothing(), v -> v + "%");
        toggle("Invert left / right", prefs.invertTurn(), prefs::invertTurn);
        toggle("Invert up / down", prefs.invertPitch(), prefs::invertPitch);
        note("Normally: tip the top away to dive, toward you to climb. If this screen steers backwards, "
                + "use the invert switches; a foldable remembers them separately for each screen.");
        toggle("Center when I press OK", prefs.centerOnOk(), prefs::centerOnOk);
        toggle("Double-tap empty screen to center", prefs.doubleTapCenter(), prefs::doubleTapCenter);
    }

    private void stickSettings() {
        note("Push up to dive and pull down to climb, the same as the up and down arrows. In menus the "
                + "joystick moves the selection.");
        slider("Sensitivity", "stickSens", 50, 200, prefs.stickSensitivity(), v -> v + "%");
        slider("Dead zone", "stickDead", 0, 40, prefs.stickDeadZone(), v -> v + "%");
        slider("Gentle center", "stickSoft", 0, 100, prefs.stickSoftness(), v -> v + "%");
        toggle("Floating: center where my thumb lands", prefs.stickFloating(), prefs::stickFloating);
        toggle("Invert left / right", prefs.stickInvertTurn(), prefs::stickInvertTurn);
        toggle("Invert up / down", prefs.stickInvertPitch(), prefs::stickInvertPitch);
    }

    private void showAll(boolean on, int scrollTo) {
        for (String[] b : ControlLayout.ALL) prefs.shown(b[0], on);
        host.settingsChanged();
        build(scrollTo);
    }

    private void title(String text) {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTextColor(Color.rgb(240, 190, 80));
        t.setTextSize(18);
        t.setPadding(0, (int) (18 * dp), 0, (int) (6 * dp));
        list.addView(t);
    }

    private TextView note(String text) {
        TextView t = new TextView(activity);
        t.setText(text);
        t.setTextColor(Color.rgb(170, 176, 186));
        t.setTextSize(13);
        t.setPadding(0, (int) (4 * dp), 0, (int) (6 * dp));
        list.addView(t);
        return t;
    }

    private void button(String text, Runnable action) {
        Button b = new Button(activity);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        list.addView(b);
    }

    private void toggle(String text, boolean value, Consumer<Boolean> save) {
        Switch s = new Switch(activity);
        s.setText(text);
        s.setTextColor(Color.WHITE);
        s.setChecked(value);
        s.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
        s.setOnCheckedChangeListener((v, on) -> {
            save.accept(on);
            host.settingsChanged();
        });
        list.addView(s);
    }

    private void slider(String text, String key, int min, int max, int value, IntFunction<String> shown) {
        TextView label = new TextView(activity);
        label.setTextColor(Color.WHITE);
        label.setText(text + ": " + shown.apply(value));
        label.setPadding(0, (int) (10 * dp), 0, 0);
        list.addView(label);
        SeekBar bar = new SeekBar(activity);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(value);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                label.setText(text + ": " + shown.apply(v));
                if (fromUser) {
                    prefs.number(key, v);
                    host.settingsChanged();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        list.addView(bar);
    }
}
