package org.pwport.pacificwarriors;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** The small box shown while the controls are being rearranged. It sits over the
 *  picture, at the top or bottom, whichever covers fewer controls. */
final class EditorPanel extends LinearLayout implements TouchOverlay.Editor {
    private static final int SMALLEST = 50, LARGEST = 200;      // percent
    private static final int WIDEST = 100;                      // arrow spacing, percent of a key

    private final Activity activity;
    private final TouchOverlay overlay;
    private final TextView title, sizeLabel, spreadLabel;
    private final SeekBar size, spread;
    private final LinearLayout forKeys;
    private final Button hide;
    private final LinearLayout forOne;
    private final float dp;
    private boolean atBottom;

    EditorPanel(Activity a, TouchOverlay overlay, Runnable done) {
        super(a);
        this.activity = a;
        this.overlay = overlay;
        dp = a.getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setClickable(true);
        GradientDrawable back = new GradientDrawable();
        back.setColor(Color.argb(240, 24, 27, 33));
        back.setCornerRadius(12 * dp);
        setBackground(back);
        int pad = (int) (12 * dp);
        setPadding(pad, pad, pad, pad);

        title = text(this, 16);
        forOne = new LinearLayout(a);
        forOne.setOrientation(VERTICAL);
        addView(forOne, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sizeLabel = text(forOne, 14);
        size = new SeekBar(a);
        size.setMin(SMALLEST);
        size.setMax(LARGEST);
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                sizeLabel.setText("Size " + v + "%");
                if (fromUser) overlay.selectedScale(v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        forOne.addView(size, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        forKeys = new LinearLayout(a);
        forKeys.setOrientation(VERTICAL);
        forOne.addView(forKeys, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        spreadLabel = text(forKeys, 14);
        spread = new SeekBar(a);
        spread.setMax(WIDEST);
        spread.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean fromUser) {
                spreadLabel.setText("Space between arrows: " + v + "%");
                if (fromUser) overlay.selectedSpread(v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        forKeys.addView(spread, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout one = row(forOne);
        hide = button(one, "Hide", () -> { overlay.toggleSelected(); selectionChanged(); });
        button(one, "Reset this one", () -> { overlay.resetSelected(); selectionChanged(); });

        LinearLayout all = row(this);
        button(all, "Reset all", () -> { overlay.resetPlaces(); selectionChanged(); });
        button(all, "Move box", () -> { atBottom = !atBottom; place(); });
        button(all, "Done", done);
        selectionChanged();
    }

    private TextView text(LinearLayout into, int sp) {
        TextView v = new TextView(activity);
        v.setTextColor(Color.WHITE);
        v.setTextSize(sp);
        into.addView(v);
        return v;
    }

    private LinearLayout row(LinearLayout into) {
        LinearLayout r = new LinearLayout(activity);
        into.addView(r, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private Button button(LinearLayout row, String label, Runnable action) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        row.addView(b, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private int width() {
        return (int) Math.min(340 * dp, overlay.getWidth() * 0.9f);
    }

    /** choose the top or bottom of the picture, whichever is clearer */
    void dock() {
        float[] pic = overlay.picture();
        float left = (overlay.getWidth() - width()) / 2f, tall = 270 * dp;
        int above = overlay.controlsIn(left, pic[0], left + width(), pic[0] + tall);
        int below = overlay.controlsIn(left, pic[0] + pic[1] - tall, left + width(), pic[0] + pic[1]);
        atBottom = below < above;
        place();
    }

    private void place() {
        float[] pic = overlay.picture();
        RelativeLayout.LayoutParams at = new RelativeLayout.LayoutParams(width(), ViewGroup.LayoutParams.WRAP_CONTENT);
        at.addRule(RelativeLayout.CENTER_HORIZONTAL);
        int edge = (int) (8 * dp);
        if (atBottom) {
            at.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            at.bottomMargin = Math.max(edge, (int) (overlay.getHeight() - pic[0] - pic[1]) + edge);
        } else {
            at.topMargin = (int) pic[0] + edge;
        }
        setLayoutParams(at);
    }

    @Override
    public void selectionChanged() {
        String name = overlay.selectedName();
        title.setText(name == null ? "Drag a control to move it. Tap one to resize or hide it." : name);
        forOne.setVisibility(name == null ? GONE : VISIBLE);
        if (name == null) return;
        size.setProgress(overlay.selectedScale());
        sizeLabel.setText("Size " + overlay.selectedScale() + "%");
        hide.setText(overlay.selectedShown() ? "Hide" : "Show");
        forKeys.setVisibility(overlay.selectedIsKeys() ? VISIBLE : GONE);
        spread.setProgress(overlay.selectedSpread());
        spreadLabel.setText("Space between arrows: " + overlay.selectedSpread() + "%");
    }

    @Override
    public void dragging(boolean now) {
        setAlpha(now ? 0.15f : 1f);                 // out of the way while a control moves
    }
}
