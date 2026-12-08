package org.pwport.pacificwarriors;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Offered when the app starts and there is a mission to go back to. */
final class ContinuePanel extends FrameLayout {
    /** a checkpoint's level (1-30, five themes of six) as a player would say it */
    static String missionName(int level) {
        int theme = (level - 1) / 6 + 1, mission = (level - 1) % 6 + 1;
        return "Theme " + theme + (mission == 6 ? ", boss mission" : ", mission " + mission);
    }

    /** checkpoint: {level, score, lives, fresh} */
    ContinuePanel(Activity a, int[] checkpoint, Runnable onContinue, Runnable onMenu) {
        super(a);
        float dp = a.getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.argb(150, 0, 0, 0));
        setClickable(true);                      // nothing under it is touched meanwhile

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable back = new GradientDrawable();
        back.setColor(Color.argb(245, 24, 27, 33));
        back.setCornerRadius(14 * dp);
        card.setBackground(back);
        int pad = (int) (20 * dp);
        card.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(a);
        title.setText(missionName(checkpoint[0]));
        title.setTextColor(Color.rgb(240, 190, 80));
        title.setTextSize(20);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(title);

        TextView about = new TextView(a);
        about.setText((checkpoint[3] != 0 ? "A new theme" : "Score " + checkpoint[1] + "  ·  Planes " + checkpoint[2])
                + "\nThe mission starts from its beginning.");
        about.setTextColor(Color.rgb(190, 196, 206));
        about.setTextSize(14);
        about.setGravity(Gravity.CENTER_HORIZONTAL);
        about.setPadding(0, (int) (8 * dp), 0, (int) (12 * dp));
        card.addView(about);

        Button go = new Button(a);
        go.setText("Continue");
        go.setOnClickListener(v -> onContinue.run());
        card.addView(go);
        Button menu = new Button(a);
        menu.setText("Main menu");
        menu.setOnClickListener(v -> onMenu.run());
        card.addView(menu);

        int width = (int) Math.min(320 * dp, a.getResources().getDisplayMetrics().widthPixels * 0.9f);
        addView(card, new LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }
}
