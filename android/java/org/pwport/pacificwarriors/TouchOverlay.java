package org.pwport.pacificwarriors;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.DisplayCutout;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The on-screen buttons, arrow keys and joystick, over the game. Takes every touch (the game never sees
 * a stray mouse click). On empty screen: three fingers open the settings, a
 * double tap re-centers the tilt. While editing, touches move the controls
 * instead of working them.
 */
final class TouchOverlay extends View {
    interface Actions {
        void openSettings();
        void recenter(boolean announce);
    }

    /** told what happens while the controls are being rearranged */
    interface Editor {
        void selectionChanged();
        void dragging(boolean now);
    }

    private static final long MIN_PRESS_MS = 90;   // the game must see a tap for a frame or two
    private static final long BACK_HOLD_MS = 500;  // Esc leaves a mission at once: no stray taps

    private final Prefs prefs;
    private final Actions actions;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final SparseArray<ControlLayout.Button> held = new SparseArray<>();   // pointer id -> button
    private final Set<Integer> empty = new HashSet<>();                           // pointers on no button
    private final Map<Integer, Integer> keyUsers = new HashMap<>();               // key -> pointers holding it
    private final Map<Integer, Long> keyDownAt = new HashMap<>();
    private final Map<Integer, Runnable> keyUps = new HashMap<>();
    private final SparseArray<int[]> dpadKeys = new SparseArray<>();
    private ControlLayout layout;
    private int mode;                            // Prefs.TILT, STICK or KEYS
    private int stickPointer = -1;               // who has the joystick
    private float originX, originY, thumbX, thumbY;
    private Editor editor;                       // set while rearranging
    private String selected;                     // id of the control being changed
    private int dragPointer = -1;
    private float dragX, dragY, downX, downY;
    private boolean moved;
    private long lastEmptyTap;
    private boolean backSent;
    private final Runnable sendBack = () -> {
        backSent = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        keyDown(ControlLayout.KEY_ESC);
        keyUp(ControlLayout.KEY_ESC);
    };

    TouchOverlay(Context c, Prefs prefs, Actions actions) {
        super(c);
        this.prefs = prefs;
        this.actions = actions;
    }

    void refresh() {
        releaseAll();
        rebuild();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        refresh();
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        post(this::refresh);
        return super.onApplyWindowInsets(insets);
    }

    private void rebuild() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        int top = 0;
        WindowInsets insets = getRootWindowInsets();
        DisplayCutout cutout = insets != null && android.os.Build.VERSION.SDK_INT >= 28 ? insets.getDisplayCutout() : null;
        if (cutout != null) top = cutout.getSafeInsetTop();
        mode = prefs.steering();
        layout = new ControlLayout(w, h, getResources().getDisplayMetrics().density, top, prefs.size() / 100f,
                prefs.padSize() / 100f, prefs.padRight(), prefs.padUp());
        for (ControlLayout.Button b : layout.buttons)
            layout.customize(b, prefs.placeX(shape(), saveAs(b)), prefs.placeY(shape(), saveAs(b)),
                    prefs.scale(shape(), saveAs(b)) / 100f, prefs.spread(shape()) / 100f, isKeys(b));
        Native.setPictureTop(layout.stacked ? (int) layout.picTop : -1);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (layout == null) return;
        int normal = prefs.opacity() * 255 / 100;
        if (editor != null) {
            canvas.drawColor(Color.argb(90, 0, 0, 0));
            normal = Math.max(normal, 150);             // all of them easy to see
        }
        for (ControlLayout.Button b : layout.buttons) {
            if (editor != null ? !relevant(b) : !visible(b)) continue;
            int alpha = prefs.shown(b.id) ? normal : 25;   // hidden ones are drawn faint while editing
            if (b.id.equals("dpad")) {
                if (mode == Prefs.STICK) drawStick(canvas, b, alpha);
                else drawArrowKeys(canvas, b, alpha);
                continue;
            }
            boolean down = isHeld(b);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(down ? Color.argb(Math.min(255, alpha + 60), 230, 200, 120) : Color.argb(alpha, 60, 66, 76));
            canvas.drawCircle(b.x, b.y, b.r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, b.r * 0.045f));
            paint.setColor(Color.argb(Math.min(255, alpha + 70), 235, 235, 235));
            canvas.drawCircle(b.x, b.y, b.r, paint);
            paint.setStyle(Paint.Style.FILL);
            if (!prefs.shown(b.id)) paint.setColor(Color.argb(110, 235, 235, 235));
            paint.setTextAlign(Paint.Align.CENTER);
            float size = b.label.length() <= 2 ? b.r * 0.85f : b.r * 1.55f / Math.max(3.2f, b.label.length() * 0.68f);
            paint.setTextSize(size);
            paint.setFakeBoldText(true);
            canvas.drawText(b.label, b.x, b.y - (paint.ascent() + paint.descent()) / 2, paint);
        }
        ControlLayout.Button chosen = editor != null ? chosen() : null;
        if (chosen != null) {
            float[] e = ControlLayout.extent(chosen, isKeys(chosen));
            float gap = 4 * getResources().getDisplayMetrics().density;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(gap * 0.7f);
            paint.setColor(Color.rgb(255, 196, 60));
            canvas.drawRoundRect(e[0] - gap, e[1] - gap, e[2] + gap, e[3] + gap, gap * 2, gap * 2, paint);
        }
    }

    private boolean visible(ControlLayout.Button b) {
        return prefs.shown(b.id) && relevant(b);
    }

    private boolean relevant(ControlLayout.Button b) {
        // re-centering means nothing unless the plane is steered by tilting
        return mode == Prefs.TILT || !b.id.equals("center");
    }

    private void fill(boolean down, int alpha) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(down ? Color.argb(Math.min(255, alpha + 60), 230, 200, 120) : Color.argb(alpha, 60, 66, 76));
    }

    private void edge(float width, int alpha) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, width));
        paint.setColor(Color.argb(Math.min(255, alpha + 70), 235, 235, 235));
    }

    private void drawArrowKeys(Canvas canvas, ControlLayout.Button pad, int alpha) {
        float[][] keys = ControlLayout.arrowKeys(pad);
        int[] codes = {ControlLayout.KEY_UP, ControlLayout.KEY_LEFT, ControlLayout.KEY_DOWN, ControlLayout.KEY_RIGHT};
        float[] turn = {0, 270, 180, 90};
        for (int i = 0; i < 4; i++) {
            float[] k = keys[i];
            float side = k[2] - k[0], round = side * 0.16f, cx = (k[0] + k[2]) / 2, cy = (k[1] + k[3]) / 2;
            fill(keyUsers.containsKey(codes[i]) && keyUsers.get(codes[i]) > 0, alpha);
            canvas.drawRoundRect(k[0], k[1], k[2], k[3], round, round, paint);
            edge(side * 0.03f, alpha);
            canvas.drawRoundRect(k[0], k[1], k[2], k[3], round, round, paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.save();
            canvas.rotate(turn[i], cx, cy);
            Path p = new Path();
            p.moveTo(cx, cy - side * 0.22f);
            p.lineTo(cx - side * 0.24f, cy + side * 0.16f);
            p.lineTo(cx + side * 0.24f, cy + side * 0.16f);
            p.close();
            canvas.drawPath(p, paint);
            canvas.restore();
        }
    }

    private void drawStick(Canvas canvas, ControlLayout.Button pad, int alpha) {
        boolean held = stickPointer >= 0;
        float cx = held ? originX : pad.x, cy = held ? originY : pad.y;
        fill(false, alpha * 2 / 3);
        canvas.drawCircle(cx, cy, pad.r, paint);
        edge(pad.r * 0.04f, alpha);
        canvas.drawCircle(cx, cy, pad.r, paint);
        float dx = held ? thumbX - cx : 0, dy = held ? thumbY - cy : 0;
        float far = (float) Math.hypot(dx, dy), reach = pad.r * 0.65f;
        if (far > reach) {
            dx *= reach / far;
            dy *= reach / far;
        }
        fill(held, Math.min(255, alpha + 50));
        canvas.drawCircle(cx + dx, cy + dy, pad.r * 0.42f, paint);
        edge(pad.r * 0.04f, alpha);
        canvas.drawCircle(cx + dx, cy + dy, pad.r * 0.42f, paint);
    }

    private boolean isHeld(ControlLayout.Button b) {
        for (int i = 0; i < held.size(); i++) if (held.valueAt(i) == b) return true;
        return false;
    }

    private ControlLayout.Button hit(float x, float y) {
        ControlLayout.Button best = null;
        float bestScore = 1.2f;   // a little forgiveness around each button
        ControlLayout.Button pad = null;
        for (ControlLayout.Button b : layout.buttons) {
            if (!visible(b)) continue;
            float score = (float) Math.hypot(x - b.x, y - b.y) / b.r;
            if (b.id.equals("dpad")) {
                pad = b;
                if (mode != Prefs.STICK) score = ControlLayout.arrowScore(b, x, y);
            }
            if (score < bestScore) { best = b; bestScore = score; }
        }
        // a floating joystick starts wherever the thumb lands near it
        if (best == null && pad != null && mode == Prefs.STICK && prefs.stickFloating()
                && Math.abs(x - pad.x) < pad.r * 1.8f && Math.abs(y - pad.y) < pad.r * 1.8f) best = pad;
        return best;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (layout == null) return true;
        if (editor != null) {
            editTouch(e);
            return true;
        }
        int action = e.getActionMasked(), i = e.getActionIndex(), id = e.getPointerId(i);
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                press(id, e.getX(i), e.getY(i));
                break;
            case MotionEvent.ACTION_MOVE:
                for (int k = 0; k < e.getPointerCount(); k++) {
                    ControlLayout.Button b = held.get(e.getPointerId(k));
                    if (b != null && b.id.equals("dpad")) steer(e.getPointerId(k), b, e.getX(k), e.getY(k));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                release(id);
                break;
            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                break;
        }
        invalidate();
        return true;
    }

    /* ---- rearranging ---- */

    private String shape() { return layout.stacked ? "s_" : "w_"; }

    private boolean isKeys(ControlLayout.Button b) { return b.id.equals("dpad") && mode != Prefs.STICK; }

    /** the joystick and the arrow keys are placed separately */
    private String saveAs(ControlLayout.Button b) {
        return b.id.equals("dpad") && mode == Prefs.STICK ? "stick" : b.id;
    }

    private ControlLayout.Button chosen() {
        if (layout != null)
            for (ControlLayout.Button b : layout.buttons) if (b.id.equals(selected) && relevant(b)) return b;
        return null;
    }

    private void editTouch(MotionEvent e) {
        int action = e.getActionMasked(), i = e.getActionIndex();
        if (action == MotionEvent.ACTION_DOWN) {
            float x = e.getX(i), y = e.getY(i), bestScore = 1.2f;
            ControlLayout.Button best = null;
            for (ControlLayout.Button b : layout.buttons) {
                if (!relevant(b)) continue;
                float score = isKeys(b) ? ControlLayout.arrowScore(b, x, y)
                        : (float) Math.hypot(x - b.x, y - b.y) / b.r;
                if (score < bestScore) { best = b; bestScore = score; }
            }
            selected = best == null ? null : best.id;
            dragPointer = best == null ? -1 : e.getPointerId(i);
            moved = false;
            if (best != null) {
                downX = x;
                downY = y;
                dragX = best.x - x;
                dragY = best.y - y;
            }
            editor.selectionChanged();
        } else if (action == MotionEvent.ACTION_MOVE) {
            int k = e.findPointerIndex(dragPointer);
            ControlLayout.Button b = chosen();
            if (k < 0 || b == null) return;
            float x = e.getX(k), y = e.getY(k);
            if (!moved && Math.hypot(x - downX, y - downY) < 6 * getResources().getDisplayMetrics().density) return;
            if (!moved) editor.dragging(true);
            moved = true;
            layout.move(b, x + dragX, y + dragY, isKeys(b));
        } else if (action == MotionEvent.ACTION_CANCEL
                || (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                && e.getPointerId(i) == dragPointer) {
            drop();
        }
        invalidate();
    }

    private void drop() {
        ControlLayout.Button b = chosen();
        dragPointer = -1;
        if (!moved) return;                      // a tap does not pin the control down
        moved = false;
        if (b != null) prefs.place(shape(), saveAs(b), b.x / layout.width, b.y / layout.height);
        if (editor != null) editor.dragging(false);
    }

    void edit(Editor e) {
        releaseAll();
        editor = e;
        selected = null;
        refresh();
    }

    void endEdit() {
        drop();
        editor = null;
        selected = null;
        refresh();
    }

    boolean editing() { return editor != null; }

    /** the chosen control's name, or null */
    String selectedName() {
        ControlLayout.Button b = chosen();
        if (b == null) return null;
        if (b.id.equals("dpad")) return mode == Prefs.STICK ? "Joystick" : "Arrow keys";
        return b.name;
    }

    int selectedScale() {
        ControlLayout.Button b = chosen();
        return b == null ? 100 : prefs.scale(shape(), saveAs(b));
    }

    void selectedScale(int percent) {
        ControlLayout.Button b = chosen();
        if (b == null) return;
        prefs.scale(shape(), saveAs(b), percent);
        refresh();
    }

    boolean selectedIsKeys() {
        ControlLayout.Button b = chosen();
        return b != null && isKeys(b);
    }

    int selectedSpread() { return layout == null ? 0 : prefs.spread(shape()); }

    void selectedSpread(int percent) {
        if (!selectedIsKeys()) return;
        prefs.spread(shape(), percent);
        refresh();
    }

    boolean selectedShown() {
        ControlLayout.Button b = chosen();
        return b != null && prefs.shown(b.id);
    }

    void toggleSelected() {
        ControlLayout.Button b = chosen();
        if (b == null) return;
        prefs.shown(b.id, !prefs.shown(b.id));
        invalidate();
    }

    void resetSelected() {
        ControlLayout.Button b = chosen();
        if (b == null) return;
        prefs.unplace(shape(), saveAs(b));
        refresh();
    }

    /** every control's place and size, on this shape of screen */
    void resetPlaces() {
        if (layout == null) return;
        for (ControlLayout.Button b : layout.buttons) prefs.unplace(shape(), saveAs(b));
        refresh();
    }

    /** {top, height} of the game picture, where the editing box can sit */
    float[] picture() {
        return layout == null ? new float[] {0, getHeight()} : new float[] {layout.picTop, layout.picHeight};
    }

    /** how many controls reach into this part of the screen */
    int controlsIn(float left, float top, float right, float bottom) {
        int n = 0;
        if (layout != null) for (ControlLayout.Button b : layout.buttons) {
            if (!relevant(b)) continue;
            float[] e = ControlLayout.extent(b, isKeys(b));
            if (e[0] < right && e[2] > left && e[1] < bottom && e[3] > top) n++;
        }
        return n;
    }

    private void press(int pointer, float x, float y) {
        ControlLayout.Button b = hit(x, y);
        if (b != null && b.id.equals("dpad") && mode == Prefs.STICK) {
            if (stickPointer >= 0) return;           // one thumb at a time
            stickPointer = pointer;
            originX = prefs.stickFloating() ? x : b.x;
            originY = prefs.stickFloating() ? y : b.y;
        }
        if (b == null) {
            empty.add(pointer);
            if (empty.size() >= 3) {
                actions.openSettings();
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (empty.size() == 1 && prefs.doubleTapCenter() && now - lastEmptyTap < 350) {
                actions.recenter(true);
                lastEmptyTap = 0;
            } else {
                lastEmptyTap = now;
            }
            return;
        }
        held.put(pointer, b);
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        switch (b.id) {
            case "gear": break;                    // acts on release
            case "center": actions.recenter(true); break;
            case "back":
                backSent = false;
                removeCallbacks(sendBack);
                postDelayed(sendBack, BACK_HOLD_MS);
                break;
            case "dpad": steer(pointer, b, x, y); break;
            default:
                if (b.id.equals("ok") && prefs.centerOnOk()) actions.recenter(false);
                keyDown(b.key);
                // OK is Space too: the screen after a won level only listens to that
                if (b.id.equals("ok")) keyDown(ControlLayout.KEY_SPACE);
        }
    }

    private void steer(int pointer, ControlLayout.Button b, float x, float y) {
        if (mode == Prefs.STICK) {
            if (pointer == stickPointer) moveStick(pointer, b, x, y);
            return;
        }
        int arrows = ControlLayout.arrowsAt(b, x, y);
        hold(pointer,
                (arrows & ControlLayout.LEFT) != 0 ? ControlLayout.KEY_LEFT
                        : (arrows & ControlLayout.RIGHT) != 0 ? ControlLayout.KEY_RIGHT : 0,
                (arrows & ControlLayout.UP) != 0 ? ControlLayout.KEY_UP
                        : (arrows & ControlLayout.DOWN) != 0 ? ControlLayout.KEY_DOWN : 0);
    }

    /** In flight the joystick is the game's joystick; menus only know arrow keys. */
    private void moveStick(int pointer, ControlLayout.Button b, float x, float y) {
        thumbX = x;
        thumbY = y;
        float travel = b.r * 0.7f * 100 / prefs.stickSensitivity(), dead = prefs.stickDeadZone() / 100f;
        if (Native.flying()) {
            hold(pointer, 0, 0);
            float[] s = ControlLayout.stick(x - originX, y - originY, travel, dead, prefs.stickSoftness() / 100f);
            Native.setStick(prefs.stickInvertTurn() ? -s[0] : s[0], prefs.stickInvertPitch() ? -s[1] : s[1]);
        } else {
            Native.setStick(0, 0);
            float[] s = ControlLayout.stick(x - originX, y - originY, travel, dead, 0);
            int[] now = dpadKeys.get(pointer, new int[] {0, 0});
            boolean across = Math.abs(s[0]) > Math.abs(s[1]);
            float push = Math.abs(across ? s[0] : s[1]);
            float need = now[0] != 0 || now[1] != 0 ? 0.35f : 0.55f;     // no chatter at the threshold
            int h = 0, v = 0;
            if (push > need) {
                if (across) h = s[0] < 0 ? ControlLayout.KEY_LEFT : ControlLayout.KEY_RIGHT;
                else v = s[1] < 0 ? ControlLayout.KEY_UP : ControlLayout.KEY_DOWN;
            }
            hold(pointer, h, v);
        }
    }

    /** the arrow keys this pointer holds, from now */
    private void hold(int pointer, int h, int v) {
        int[] now = dpadKeys.get(pointer, new int[] {0, 0});
        if (now[0] != h) { if (now[0] != 0) keyUp(now[0]); if (h != 0) keyDown(h); }
        if (now[1] != v) { if (now[1] != 0) keyUp(now[1]); if (v != 0) keyDown(v); }
        dpadKeys.put(pointer, new int[] {h, v});
    }

    private void letGoOfStick() {
        if (stickPointer < 0) return;
        stickPointer = -1;
        Native.setStick(0, 0);
    }

    private void release(int pointer) {
        empty.remove(pointer);
        ControlLayout.Button b = held.get(pointer);
        if (b == null) return;
        held.remove(pointer);
        if (b.id.equals("gear")) {
            actions.openSettings();
        } else if (b.id.equals("back")) {
            removeCallbacks(sendBack);
            if (!backSent) Toast.makeText(getContext(), "Hold BACK to go back or leave the mission", Toast.LENGTH_SHORT).show();
        } else if (b.id.equals("dpad")) {
            int[] keys = dpadKeys.get(pointer);
            if (keys != null) for (int k : keys) if (k != 0) keyUp(k);
            dpadKeys.remove(pointer);
            if (pointer == stickPointer) letGoOfStick();
            invalidate();
        } else if (b.key != 0) {
            keyUp(b.key);
            if (b.id.equals("ok")) keyUp(ControlLayout.KEY_SPACE);
        }
    }

    private void keyDown(int key) {
        int users = keyUsers.containsKey(key) ? keyUsers.get(key) : 0;
        keyUsers.put(key, users + 1);
        if (users > 0) return;
        Runnable pending = keyUps.remove(key);
        if (pending != null) removeCallbacks(pending);
        else SDLActivity.onNativeKeyDown(key);
        keyDownAt.put(key, SystemClock.uptimeMillis());
    }

    private void keyUp(int key) {
        int users = keyUsers.containsKey(key) ? keyUsers.get(key) : 0;
        if (users == 0) return;
        keyUsers.put(key, users - 1);
        if (users > 1) return;
        long wait = MIN_PRESS_MS - (SystemClock.uptimeMillis() - keyDownAt.get(key));
        Runnable up = () -> { keyUps.remove(key); SDLActivity.onNativeKeyUp(key); invalidate(); };
        if (wait <= 0) {
            up.run();
        } else {
            keyUps.put(key, up);
            postDelayed(up, wait);
        }
    }

    /** Let go of everything (settings opening, app leaving the screen). */
    void releaseAll() {
        removeCallbacks(sendBack);
        for (Map.Entry<Integer, Integer> k : keyUsers.entrySet())
            if (k.getValue() > 0 || keyUps.containsKey(k.getKey())) SDLActivity.onNativeKeyUp(k.getKey());
        for (Runnable r : keyUps.values()) removeCallbacks(r);
        keyUps.clear();
        keyUsers.clear();
        held.clear();
        dpadKeys.clear();
        empty.clear();
        letGoOfStick();
        invalidate();
    }
}
