package com.underarmcape.bardroid;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The launcher's controls guide (Kailil, 2027-01-01: "have a link to the controlls wiki or have simple scrfeenshot
 * guides"): a few pictures with a few words, for touch, the gamepad, and the mouse and keyboard. The pictures come from
 * the long guide's (docs/GUIDE.md, docs/guide/img) through tools/make-launcher-art.py; the two drawn ones, the mouse and
 * the keys (BAR's Grid preset), from the same tool.
 */
final class LauncherGuide {
    private LauncherGuide() {}

    // {title, words, picture (0: none)}
    private static final Object[][] TOUCH = {
            { "Your screen", "The game on top, the touch dock below it. Drag to pan, pinch to zoom, twist two fingers to turn.",
                    R.drawable.guide_overview },
            { "Pick units and send them", "Tap a unit to pick it, twice for all of its type on the screen. Tap, then drag: a box.\n"
                    + "Hold a finger on the map to send them: on the ground they move, on an enemy they attack, on a friend they guard or repair. "
                    + "Keep dragging to draw a path or a line.", R.drawable.guide_army },
            { "Build", "Pick your commander or a builder. Tap a building once for its numbers, again to take it. Tap the map, then PLACE.\n"
                    + "With QUEUE on, each one waits its turn and you can place the next.", R.drawable.guide_place },
            { "Orders", "With units picked, what they build is on the left and their orders are on the right. Tap an order, then the map.",
                    R.drawable.guide_dock },
            { "The camera with one finger", "Slide on the ring or on the two lines at the edge: one way zooms, the other turns.\n"
                    + "Swipe three fingers up for the whole map, down for your commander.", R.drawable.guide_camera },
            { "Held sideways", "The dock sits in one bottom corner, for one thumb. Its arrow moves it to the other side.",
                    R.drawable.guide_sideways },
            { "Good to know", "Hold three fingers on the screen to move and size the panels.\n"
                    + "Android's Back puts away what is open, one thing at a time.", 0 },
    };
    private static final Object[][] PAD = {
            { "Move and pick", "Left stick pans, right stick turns and zooms. The pointer stays in the middle.\n"
                    + "A picks. Hold A for a circle that picks your units as you pan; with X held as well, choose which kinds.",
                    R.drawable.guide_pad_filters },
            { "Send units", "X is the smart order: move, attack, repair or guard, whatever is under the pointer. Hold X and draw a path with the left stick.\n"
                    + "Hold RT to queue. B cancels.", 0 },
            { "Build", "RB opens the build menu: the D-pad steps, A takes a building.\n"
                    + "Then A places it, X places it and keeps it, D-pad left and right turn it.", 0 },
            { "Orders", "Back + RB opens all orders. Quick ones: LB + A fight, LB + X attack, LB + Y patrol, LB + B stop.",
                    R.drawable.guide_pad_orders },
            { "The D-gun", "LB + RB + the right stick pressed. The right stick aims, the left one walks, RT fires, B leaves.",
                    R.drawable.guide_pad_dgun },
            { "Find your units", "D-pad down: your commander. D-pad left and right: idle builders. Start + D-pad: your control groups.", 0 },
    };
    private static final Object[][] MOUSE = {
            { "The mouse", "BAR as on a PC: its own screen, every key and button. Hold Shift to queue orders.", R.drawable.guide_mouse },
            { "The keys", "BAR's Grid keys. With a builder picked, the blue keys are its build menu: the bottom row picks a kind, "
                    + "then every key is the building at its place. With other units they give the orders written on them.\n"
                    + "All of them: Keys, on BAR's top bar in a game.", R.drawable.guide_keys },
            { "Touch and gamepad", "BAR changes to the mouse as soon as you use one, and nothing on the screen changes back while you play. "
                    + "Three quick taps on the screen bring the touch controls back.\n"
                    + "\"Mouse and keyboard only\" under Controls keeps them off for good.", 0 },
    };

    /** The guide for one way to play (InputMode.TOUCH, PAD or MOUSE), into an empty list. */
    static void fill(LinearLayout list, String input) {
        Context c = list.getContext();
        float dp = c.getResources().getDisplayMetrics().density;
        list.removeAllViews();
        for (Object[] e : InputMode.PAD.equals(input) ? PAD : InputMode.MOUSE.equals(input) ? MOUSE : TOUCH) {
            TextView head = new TextView(c);
            head.setTextAppearance(R.style.LauncherGuideHead);
            head.setText((String) e[0]);
            head.setPadding(0, Math.round(14 * dp), 0, Math.round(4 * dp));
            list.addView(head);
            if ((Integer) e[2] != 0) {
                ImageView v = new Picture(c, Math.round(340 * dp));
                v.setImageResource((Integer) e[2]);
                v.setContentDescription((String) e[0]);
                list.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            TextView words = new TextView(c);
            words.setTextAppearance(R.style.LauncherGuideWords);
            words.setText((String) e[1]);
            words.setPadding(0, Math.round(6 * dp), 0, Math.round(6 * dp));
            list.addView(words);
        }
    }

    /** A picture as wide as the page, or as tall as it may be: a tall phone's whole screen would fill two of them. */
    private static final class Picture extends androidx.appcompat.widget.AppCompatImageView {
        private final int tallest;

        Picture(Context c, int tallest) {
            super(c);
            this.tallest = tallest;
            setScaleType(ScaleType.FIT_START);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            Drawable d = getDrawable();
            int w = MeasureSpec.getSize(widthSpec);
            if (d == null || d.getIntrinsicWidth() <= 0) { setMeasuredDimension(w, 0); return; }
            // (no wider than twice its own pixels: a small one over an unfolded screen's width was all blur)
            int h = Math.min(tallest, Math.round(Math.min(w, d.getIntrinsicWidth() * 2f) * d.getIntrinsicHeight() / d.getIntrinsicWidth()));
            setMeasuredDimension(w, h);
        }
    }
}
