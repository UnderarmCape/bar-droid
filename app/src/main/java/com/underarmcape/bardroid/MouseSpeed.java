package com.underarmcape.bardroid;

import android.content.ContentResolver;
import android.os.Build;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.VelocityTracker;

/**
 * Android's own mouse speed for a mouse the game holds ({@link MouseHold}). While an app holds the mouse, Android hands
 * out the mouse's raw counts: none of the speed the player set, slow moves half as far and fast ones a quarter, the
 * wheel without its boost. This puts both back the way Android does it, so holding changes nothing in the hand:
 * frameworks/native AccelerationCurve.cpp, VelocityControl.cpp and InputReaderBase.h (read 2027-01-01), the speed taken
 * by the same VelocityTracker. tools/mouse-feel-test.ps1 compares the two on a phone.
 *
 * One thing no app can read: since a late Android 16 a switch of Android's own multiplies the counts by the display's
 * density / 320 before all that (1.41 on the dev phone, Android 17). So it is learned from the free pointer ({@link
 * #free}): while it is slow, each report moves it by whole steps of one count's length, and the shortest step says it.
 * It is the display's: a Fold's two screens, a monitor and a changed resolution each have their own ({@link MouseHold}
 * keeps them).
 */
final class MouseSpeed {
    /** Before Android 14 a held mouse's counts come turned with the screen, or with a speed already: not held there. */
    static final int FROM_SDK = 34;

    private static final float MM = 25.4f / 800;   // (Android takes every mouse for one of 800 counts an inch)
    private static final long STOP_MS = 500;       // (no report for so long: a new movement)
    // the pointer's curve since Android 15: up to this speed in mm/s, gain + reciprocal / speed
    private static final float[][] CURVE = {{32.002f, 3.19f, 0}, {52.83f, 4.79f, -51.254f}, {119.124f, 7.28f, -182.737f},
            {Float.POSITIVE_INFINITY, 15.04f, -1107.556f}};
    private static final int GIVE_UP = 300;   // (so many slow reports that are no whole steps: this Android does it otherwise)
    private static final int[] FACTORS = {1, 2, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 16, 18, 20};   // pointer speed -7 to 7

    /** The speed of what has moved, in counts (or wheel steps) a second. */
    private static final class Track {
        private final VelocityTracker tracker = VelocityTracker.obtain();
        private float x, y;
        private long last = Long.MIN_VALUE / 2;

        float speed(float dx, float dy, long at) {
            if (at >= last + STOP_MS) { tracker.clear(); x = y = 0; }
            last = at;
            x += dx;
            y += dy;
            MotionEvent e = MotionEvent.obtain(at, at, MotionEvent.ACTION_HOVER_MOVE, x, y, 0);
            tracker.addMovement(e);
            e.recycle();
            tracker.computeCurrentVelocity(1000);
            return (float) Math.hypot(tracker.getXVelocity(), tracker.getYVelocity());
        }
    }

    private final Track pointer = new Track(), wheelX = new Track(), wheelY = new Track();
    private final Track out = new Track();                   // the free pointer's, in display pixels
    private final float[] steps = new float[24];             // its last slow reports
    private int stepsSeen, alike;                            // ... how many so far; the last ones of one length
    private float scale;
    private boolean simple;     // Android 14's speed (15 had both, by a switch)
    private boolean learned;    // seen on the free pointer, now or by an earlier game (know)
    private int speed;                                       // Android's pointer speed, -7 to 7
    private boolean accelerated = true, wheelBoost = true;
    private float wheelScale = 1;

    MouseSpeed() { forget(); }

    /** Another display: a guess by Android's version until its factor is seen. */
    void forget() {
        scale = Build.VERSION.SDK_INT >= 36 ? DisplayMetrics.DENSITY_DEVICE_STABLE / 320f : 1;
        simple = Build.VERSION.SDK_INT < 35;
        learned = false;
        stepsSeen = alike = 0;
    }

    /** What an earlier game learned on this display: {@link #scale()}, 0 for Android 14's curve. */
    void know(float scale) {
        simple = scale == 0;
        this.scale = simple ? 1 : scale;
        learned = true;
    }

    float scale() { return simple ? 0 : scale; }

    /** The player's mouse settings in Android, read as the game takes the mouse. */
    void read(ContentResolver r) {
        speed = Math.max(-7, Math.min(7, setting(r, "pointer_speed", 0)));
        accelerated = setting(r, "mouse_pointer_acceleration_enabled", 1) != 0;   // (Android 16)
        wheelBoost = setting(r, "mouse_scrolling_acceleration", 1) != 0;
        wheelScale = wheelBoost ? 1 : (float) Math.pow(2, setting(r, "mouse_scrolling_speed", 0) / 4.0);
    }

    private static int setting(ContentResolver r, String name, int unset) {
        try {
            return Settings.System.getInt(r, name, unset);
        } catch (RuntimeException e) {   // (Android keeps some of its settings to itself: as if never changed)
            return unset;
        }
    }

    /** The factor was seen on the free pointer; before that it is a guess by Android's version. */
    boolean learned() { return learned; }
    /** Learned, or no use in waiting for it any longer. */
    boolean ready() { return learned || stepsSeen >= GIVE_UP; }
    String learnedText() { return (simple ? "Android 14's" : "Android 15's") + " curve, counts x " + scale + (learned ? "" : " (a guess)"); }

    /** An event of Android's free mouse pointer, whose speed is to be met. */
    void free(MotionEvent e) {
        if (learned || !e.isFromSource(InputDevice.SOURCE_MOUSE)) return;
        int a = e.getActionMasked();
        if (a != MotionEvent.ACTION_HOVER_MOVE && a != MotionEvent.ACTION_MOVE) return;
        for (int i = 0; i <= e.getHistorySize() && !learned; i++) {
            boolean past = i < e.getHistorySize();
            float dx = past ? e.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i) : e.getAxisValue(MotionEvent.AXIS_RELATIVE_X);
            float dy = past ? e.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i) : e.getAxisValue(MotionEvent.AXIS_RELATIVE_Y);
            if (dx == 0 && dy == 0) continue;
            // (slow enough for the first, even part of either curve)
            if (out.speed(dx, dy, past ? e.getHistoricalEventTime(i) : e.getEventTime()) > slow()) continue;
            step(Math.abs(dx));
            step(Math.abs(dy));
        }
    }

    /** In display pixels a second: a third of the newer curve's first part, and within Android 14's (500). */
    private float slow() {
        float most = CURVE[0][0] / MM * 0.064f * FACTORS[speed + 7] * CURVE[0][1] / 3;
        return Build.VERSION.SDK_INT < 36 ? Math.min(most, 400) : most;
    }

    private void step(float px) {
        if (px == 0 || learned) return;
        alike = stepsSeen > 0 && Math.abs(px / steps[(stepsSeen - 1) % steps.length] - 1) < 0.02f ? alike + 1 : 1;
        steps[stepsSeen++ % steps.length] = px;
        if (stepsSeen < steps.length) return;
        float one = Float.MAX_VALUE;
        for (float s : steps) one = Math.min(one, s);
        boolean two = false;
        for (float s : steps) {
            if (Math.abs(s / one - Math.round(s / one)) > 0.02f) return;   // (not whole steps of it: look on)
            two |= Math.round(s / one) != 1;
        }
        float old = (float) Math.pow(2, speed / 4.0), by = one / (0.064f * FACTORS[speed + 7] * CURVE[0][1]);
        boolean fourteen = Build.VERSION.SDK_INT < 36 && Math.abs(one / old - 1) < 0.01f;
        if (!fourteen && (by < 0.4f || by > 2.6f)) return;   // (no density a display has)
        // (all of one length: two counts each, perhaps, unless it is a factor expected here or goes on and on)
        float here = DisplayMetrics.DENSITY_DEVICE_STABLE / 320f;
        if (!two && !fourteen && alike < GIVE_UP / 2 && Math.abs(by - 1) > 0.01f && Math.abs(by / here - 1) > 0.01f) return;
        simple = fourteen;
        scale = fourteen ? 1 : by;
        learned = true;
    }

    /** What one report of the mouse is multiplied by: display pixels a count. At in ms, as the events' times. */
    float pointer(float dx, float dy, long at) {
        if (dx == 0 && dy == 0) return 0;
        float v = pointer.speed(dx * scale, dy * scale, at);
        if (simple) return simple((float) Math.pow(2, speed / 4.0), v, 500, 3000, 3);
        return scale * (accelerated ? curve(speed, v) : 1 + (speed + 7) * 2.5f / 14);
    }

    /** What one turn of the wheel is multiplied by. */
    float wheel(float steps, boolean sideways, long at) {
        if (steps == 0) return 0;
        return simple(wheelScale, (sideways ? wheelX : wheelY).speed(steps, 0, at), 15, 50, wheelBoost ? 4 : 1);
    }

    static float curve(int pointerSpeed, float countsPerSecond) {
        float mm = countsPerSecond * MM, by = 0.064f * FACTORS[pointerSpeed + 7];
        for (float[] s : CURVE) if (mm <= s[0]) return by * (s[2] == 0 ? s[1] : s[1] + s[2] / mm);
        return by * CURVE[0][1];   // (not a number)
    }

    static float simple(float scale, float perSecond, float low, float high, float most) {
        float v = perSecond * scale;
        return v >= high ? scale * most : v > low ? scale * (1 + (v - low) / (high - low) * (most - 1)) : scale;
    }
}
