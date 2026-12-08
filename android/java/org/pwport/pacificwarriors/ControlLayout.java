package org.pwport.pacificwarriors;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the game picture and the buttons go on a given screen. No Android
 * classes, so the desktop preview draws from the same numbers as the app.
 *
 * Wide screens (a phone, a foldable's outer screen): the 4:3 picture sits in
 * the middle and the buttons go in the black bars at each side. Squarish
 * screens (an unfolded foldable, a tablet): the picture goes at the top and the
 * buttons underneath. Either way the buttons stay off the picture.
 */
public final class ControlLayout {
    public static final class Button {
        public final String id, label, name;
        public float x, y, r;           // pixels; the player may move and size each
        public float spread;            // arrow keys: extra space between them, in key widths
        public final int key;           // android.view.KeyEvent code, 0 = none
        Button(String id, String label, String name, float x, float y, float r, int key) {
            this.id = id; this.label = label; this.name = name; this.x = x; this.y = y; this.r = r; this.key = key;
        }
    }

    /** ids and their names in the settings list, in order */
    public static final String[][] ALL = {
        {"dpad", "Steering (arrow keys or joystick)"}, {"fire", "Fire guns"}, {"special", "Fire special weapon"},
        {"fast", "Faster"}, {"slow", "Slower"}, {"gun", "Next gun"}, {"spec", "Next special weapon"},
        {"w1", "Rockets"}, {"w2", "Torpedoes"}, {"w3", "Bombs"}, {"w4", "Cluster bombs"},
        {"center", "Re-center tilt"}, {"ok", "OK (Enter / Space)"}, {"back", "Back / quit mission (hold)"}, {"gear", "Settings gear"},
    };

    // KeyEvent.KEYCODE_* values
    public static final int KEY_UP = 19, KEY_DOWN = 20, KEY_LEFT = 21, KEY_RIGHT = 22;
    static final int KEY_A = 29, KEY_Z = 54, KEY_SHIFT = 59, KEY_ALT = 57, KEY_Q = 45, KEY_W = 51,
            KEY_1 = 8, KEY_2 = 9, KEY_3 = 10, KEY_4 = 11, KEY_ENTER = 66, KEY_ESC = 111, KEY_SPACE = 62;

    public final boolean stacked;
    public final int width, height;
    public final float picLeft, picTop, picWidth, picHeight;
    public final List<Button> buttons = new ArrayList<>();

    /**
     * @param w        screen width in pixels
     * @param h        screen height in pixels
     * @param density  Android's pixels per dp
     * @param topInset pixels to keep clear at the top (a camera hole)
     * @param size     button size, 1 = normal
     * @param padSize  extra size of the steering control (arrow keys or joystick)
     * @param padRight how far it is moved from the bottom left corner, in design units
     * @param padUp    likewise
     */
    public ControlLayout(int w, int h, float density, int topInset, float size,
                         float padSize, float padRight, float padUp) {
        width = w;
        height = h;
        stacked = w < h * 1.55f;
        float pw = Math.min(w, h * 4f / 3f), ph = pw * 3f / 4f;
        picWidth = pw;
        picHeight = ph;
        picLeft = (w - pw) / 2f;
        picTop = stacked ? Math.min(topInset, h - ph) : (h - ph) / 2f;

        float u = Math.min(density, Math.min(w, h) / 400f);   // one design unit
        float W = w / u, H = h / u;
        float margin = size;                                  // the steering control's, from the corner
        if (!stacked) {
            float s = size;
            add("back", "BACK", u, 30 * s, 30 * s, 21 * s, KEY_ESC);
            add("gear", "⚙", u, 80 * s, 30 * s, 21 * s, 0);
            String[] n = {"RKT", "TORP", "BOMB", "CLUS"};
            for (int i = 0; i < 4; i++) add("w" + (i + 1), n[i], u, (22 + 36 * i) * s, 84 * s, 17 * s, KEY_1 + i);
            // right hand: speed above special and fire; it stops growing where the column is full
            float t = Math.min(s, H / 350f);
            float speed = H - 206 * t;
            add("ok", "OK", u, W - 36 * t, 32 * t, 24 * t, KEY_ENTER);
            add("gun", "GUN↻", u, W - 122 * t, 86 * t, 25 * t, KEY_Q);
            add("spec", "SPC↻", u, W - 52 * t, 86 * t, 25 * t, KEY_W);
            add("fast", "FAST", u, W - 118 * t, speed, 30 * t, KEY_A);
            add("slow", "SLOW", u, W - 48 * t, speed, 30 * t, KEY_Z);
            add("special", "SPECIAL", u, W - 118 * t, H - 136 * t, 35 * t, KEY_ALT);
            add("fire", "FIRE", u, W - 62 * t, H - 62 * t, 50 * t, KEY_SHIFT);
            // re-center: between the weapon switches and the speed buttons, else on the left
            if (speed - 60 * t >= 138 * t) add("center", "CENTER", u, W - 87 * t, Math.min(150 * t, speed - 60 * t), 30 * t, 0);
            else add("center", "CENTER", u, 78 * s, 142 * s, 30 * s, 0);
        } else {
            float band = (picTop + ph) / u;                    // where the picture ends
            float s = Math.min(size, 1.2f) * Math.min(1f, (H - band) / 200f);
            margin = s;
            add("fire", "FIRE", u, W - 66 * s, H - 66 * s, 52 * s, KEY_SHIFT);
            add("special", "SPECIAL", u, W - 170 * s, H - 50 * s, 36 * s, KEY_ALT);
            add("fast", "FAST", u, W - 150 * s, H - 136 * s, 32 * s, KEY_A);
            add("slow", "SLOW", u, W - 78 * s, H - 154 * s, 32 * s, KEY_Z);
            add("gun", "GUN↻", u, W - 232 * s, H - 132 * s, 26 * s, KEY_Q);
            add("spec", "SPC↻", u, W - 290 * s, H - 132 * s, 26 * s, KEY_W);
            add("center", "CENTER", u, W - 261 * s, H - 66 * s, 30 * s, 0);
            // the middle group sits between the steering control and the right hand's buttons
            float mid = Math.min(W / 2, (160 * s + W - 318 * s) / 2);
            add("back", "BACK", u, mid - 58 * s, band + 34 * s, 22 * s, KEY_ESC);
            add("gear", "⚙", u, mid, band + 34 * s, 22 * s, 0);
            add("ok", "OK", u, mid + 58 * s, band + 34 * s, 24 * s, KEY_ENTER);
            String[] n = {"RKT", "TORP", "BOMB", "CLUS"};
            for (int i = 0; i < 4; i++) add("w" + (i + 1), n[i], u, mid + (i - 1.5f) * 40 * s, band + 90 * s, 18 * s, KEY_1 + i);
        }

        // the steering control: anchored bottom left, then sized and moved as set
        float r = 72 * margin * padSize;
        float x = clamp(10 * margin + r + padRight, r * 1.1f, W - r * 1.1f);
        float y = clamp(H - 14 * margin - r - padUp, r, H - r);
        add("dpad", "", u, x, y, r, 0);
    }

    /**
     * The player's own choice for one control: its size, and where its middle
     * is as fractions of the screen (negative: where it normally is).
     *
     * @param spread extra space between the arrow keys, in key widths
     * @param keys   the control is the arrow-key cluster, not a circle
     */
    public void customize(Button b, float fx, float fy, float scale, float spread, boolean keys) {
        if (keys) b.spread = spread;
        if (fx < 0 && scale == 1f && b.spread == 0) return;
        b.r *= scale;
        move(b, fx < 0 ? b.x : fx * width, fx < 0 ? b.y : fy * height, keys);
    }

    /** put a control's middle at x,y, as nearly as keeps all of it on the screen */
    public void move(Button b, float x, float y, boolean keys) {
        b.x = x;
        b.y = y;
        float[] e = extent(b, keys);
        b.x += Math.max(0, -e[0]) - Math.max(0, e[2] - width);
        b.y += Math.max(0, -e[1]) - Math.max(0, e[3] - height);
    }

    /** {left, top, right, bottom} of what a control draws */
    public static float[] extent(Button b, boolean keys) {
        if (!keys) return new float[] {b.x - b.r, b.y - b.r, b.x + b.r, b.y + b.r};
        float[][] k = arrowKeys(b);
        return new float[] {k[1][0], k[0][1], k[3][2], k[2][3]};
    }

    private static float clamp(float v, float low, float high) {
        return Math.max(low, Math.min(high, v));
    }

    /* ---- arrow keys, laid out as on a keyboard: up above left, down, right ---- */
    public static final int UP = 1, LEFT = 2, DOWN = 4, RIGHT = 8;

    /** {left, top, right, bottom} of the up, left, down and right keys */
    public static float[][] arrowKeys(Button pad) {
        float side = pad.r * 50 / 72, gap = pad.r * 3 / 72 + pad.spread * side, step = side + gap;
        float left = pad.x - side / 2, low = pad.y + pad.r - side, high = low - step;
        return new float[][] {
            {left, high, left + side, high + side},
            {left - step, low, left - step + side, low + side},
            {left, low, left + side, low + side},
            {left + step, low, left + step + side, low + side},
        };
    }

    /** How near a touch is to the keys: under 1.2 takes it (as for the round buttons). */
    public static float arrowScore(Button pad, float x, float y) {
        float[][] k = arrowKeys(pad);
        float l = k[1][0], t = k[0][1], r = k[3][2], b = k[2][3], near = pad.r * 0.15f;
        if (x >= l && x <= r && y >= t && y <= b) return 0.5f;
        return x >= l - near && x <= r + near && y >= t - near && y <= b + near ? 1.1f : 9f;
    }

    /**
     * Which arrows a thumb at x,y holds. It may slide from key to key; on the
     * seam between two, and in the empty corners beside "up", it holds both
     * (a diagonal). Sliding off the cluster keeps the nearest key.
     */
    public static int arrowsAt(Button pad, float x, float y) {
        float[][] k = arrowKeys(pad);
        x = clamp(x, k[1][0], k[3][2]);
        y = clamp(y, k[0][1], k[2][3]);
        // each key reaches half way across the space to its neighbour, and a little further
        float side = k[0][2] - k[0][0], gap = k[2][0] - k[1][2];
        float m = (gap + side * 0.22f) / 2;
        int held = 0;
        for (int i = 0; i < 4; i++)
            if (x >= k[i][0] - m && x <= k[i][2] + m && y >= k[i][1] - m && y <= k[i][3] + m) held |= 1 << i;
        if ((held & UP) != 0 && (held & DOWN) != 0) held &= y < (k[0][3] + k[2][1]) / 2 ? ~DOWN : ~UP;
        if (held == 0) held = UP | (x < pad.x ? LEFT : RIGHT);
        return held;
    }

    /* ---- the joystick ---- */

    /**
     * Where the stick is for a thumb dx,dy from its center.
     *
     * @param travel   distance for full deflection
     * @param dead     fraction of that which does nothing
     * @param softness 0 = straight; toward 1, gentler near the middle
     * @return x and y in -1..1, down positive; a full diagonal is 1,1
     */
    public static float[] stick(float dx, float dy, float travel, float dead, float softness) {
        float nx = dx / travel, ny = dy / travel;
        float far = (float) Math.hypot(nx, ny);
        if (far <= dead || far == 0) return new float[] {0, 0};
        float amount = Math.min(1f, (far - dead) / (1 - dead));
        float k = amount / Math.max(Math.abs(nx), Math.abs(ny));
        float[] out = {nx * k, ny * k};
        for (int i = 0; i < 2; i++) out[i] = (1 - softness) * out[i] + softness * out[i] * out[i] * out[i];
        return out;
    }

    private void add(String id, String label, float u, float x, float y, float r, int key) {
        String name = id;
        for (String[] a : ALL) if (a[0].equals(id)) name = a[1];
        buttons.add(new Button(id, label, name, x * u, y * u, r * u, key));
    }
}
