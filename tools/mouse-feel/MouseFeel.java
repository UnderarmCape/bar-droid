package com.underarmcape.bardroid;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/**
 * tools/mouse-feel-test.ps1's screen: says where Android's free pointer is, or how far a held mouse went by the app's
 * MouseSpeed, one line in logcat (tag MouseFeel) each time the mouse has rested. "am start --es do free|hold".
 */
public final class MouseFeel extends Activity {
    private final MouseSpeed speed = new MouseSpeed();
    private View view;
    private float x, y, rawX, rawY, wheel;
    private int reports;
    private final Runnable say = () -> android.util.Log.i("MouseFeel", String.format(java.util.Locale.US,
            "%s %.2f %.2f raw %.0f %.0f wheel %.3f reports %d, %s", view.hasPointerCapture() ? "held" : "free", x, y, rawX, rawY, wheel, reports, speed.learnedText()));

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        view = new View(this);
        view.setFocusableInTouchMode(true);
        view.setBackgroundColor(0xFF000000);
        setContentView(view);
        speed.read(getContentResolver());
        view.setOnCapturedPointerListener((v, e) -> held(e));
        onNewIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        boolean hold = "hold".equals(i.getStringExtra("do"));
        view.postDelayed(() -> {
            view.requestFocus();
            if (hold) { speed.read(getContentResolver()); view.requestPointerCapture(); } else view.releasePointerCapture();
        }, 400);
    }

    @Override public void onWindowFocusChanged(boolean has) { android.util.Log.i("MouseFeel", has ? "in front" : "behind"); }

    @Override public void onPointerCaptureChanged(boolean has) { android.util.Log.i("MouseFeel", has ? "captured" : "released"); }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (!e.isFromSource(InputDevice.SOURCE_MOUSE)) return super.dispatchGenericMotionEvent(e);
        speed.free(e);
        x = e.getX();
        y = e.getY();
        reports += 1 + e.getHistorySize();
        if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) wheel += e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        rest();
        return true;
    }

    private boolean held(MotionEvent e) {
        reports += 1 + e.getHistorySize();
        if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            float s = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            wheel += s * speed.wheel(s, false, e.getEventTime());
        } else {
            for (int i = 0; i <= e.getHistorySize(); i++) {
                boolean past = i < e.getHistorySize();
                float cx = past ? e.getHistoricalX(i) : e.getX(), cy = past ? e.getHistoricalY(i) : e.getY();
                float by = speed.pointer(cx, cy, past ? e.getHistoricalEventTime(i) : e.getEventTime());
                x += cx * by;
                y += cy * by;
                rawX += cx;
                rawY += cy;
            }
        }
        rest();
        return true;
    }

    private void rest() {
        view.removeCallbacks(say);
        view.postDelayed(say, 250);
    }
}
