package com.underarmcape.bardroid;

import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import com.termux.x11.LorieView;
import com.termux.x11.input.InputStub;

/**
 * The mouse held by a game, as PC games do (Android's pointer capture; Kailil agreed to try it, 2027-01-01). Without it
 * Android shows its status bar over the game once the pointer rests at the top edge, where BAR scrolls and has its
 * buttons, and the next click there opens the notification shade (mouse-phone-test, the same day).
 *
 * Held only while the mouse and keyboard have a running game ({@link InputMode}) that fills the screen and has the
 * input: not in the lobby, the floating window or a split screen, and never for a touchpad, whose raw fingers an app
 * would have to make a pointer of itself. Three taps, another window in front or the game's end let it go. The pointer
 * goes as far as Android's would have ({@link MouseSpeed}); the moves are relative, so the engine's own mouse modes
 * (the middle button's scrolling) get them too. The switch: {@link Prefs#holdMouse}, the launcher's Controls.
 * Everything here on the UI thread.
 */
final class MouseHold {
    static boolean possible() { return Build.VERSION.SDK_INT >= MouseSpeed.FROM_SDK; }

    private static final int[][] BUTTONS = {{MotionEvent.BUTTON_PRIMARY, InputStub.BUTTON_LEFT},
            {MotionEvent.BUTTON_TERTIARY, InputStub.BUTTON_MIDDLE}, {MotionEvent.BUTTON_SECONDARY, InputStub.BUTTON_RIGHT}};

    private final GameActivity activity;
    private final RtsTouch touch;
    private final ControllerBridge pad;
    private final MouseSpeed speed = new MouseSpeed();
    private boolean mouse;      // the pointer used last is a real mouse's
    private String display = "";   // the display whose mouse speed this is (its real size)
    private boolean pressed;    // ... with a button down: taken once it is up, its release belongs to the free pointer
    private int down;           // the held mouse's buttons that are down in the game
    private float x, y;         // where the held pointer went, for InputMode's "really moved"

    MouseHold(GameActivity activity, RtsTouch touch, ControllerBridge pad) {
        this.activity = activity;
        this.touch = touch;
        this.pad = pad;
    }

    /** An event of Android's free pointer (not a finger's or a pen's). */
    void free(MotionEvent e) {
        if (!possible() || !e.isFromSource(InputDevice.SOURCE_MOUSE)) return;
        InputDevice d = e.getDevice();
        boolean real = e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE && d != null && !d.supportsSource(InputDevice.SOURCE_TOUCHPAD);
        if (real && !mouse) {
            speed.read(activity.getContentResolver());
            display();
        }
        mouse = real;
        if (real && !speed.learned()) {
            speed.free(e);
            if (speed.learned() && !display()) {   // (the phone folded meanwhile: what was seen is the other screen's)
                Prefs.mouseScale(activity, display, speed.scale());
                Log.i("input", "the mouse's speed on a display of " + display + ": " + speed.learnedText());
            }
        }
        pressed = e.getButtonState() != 0;
    }

    /** The speed is the display's: what was learned on this one, else it is learned now (a Fold folded, a monitor); true: another one. */
    private boolean display() {
        Display d = activity.getWindowManager().getDefaultDisplay();
        Display.Mode m = d.getMode();
        String now = Math.min(m.getPhysicalWidth(), m.getPhysicalHeight()) + "x" + Math.max(m.getPhysicalWidth(), m.getPhysicalHeight());
        if (d.getDisplayId() != Display.DEFAULT_DISPLAY) now += " " + Integer.toHexString(d.getName().hashCode());
        if (now.equals(display)) return false;
        display = now;
        speed.forget();
        float known = Prefs.mouseScale(activity, now);
        if (known >= 0) speed.know(known);
        return true;
    }

    /** The game should have the mouse now. */
    boolean wanted() {
        LorieView v = activity.getLorieView();
        return Prefs.holdMouse && possible() && mouse && InputMode.NOW.mouse() && v != null && v.connected()
                && activity.hasWindowFocus() && !activity.isInMultiWindowMode() && !activity.isInPictureInPictureMode()
                && touch.gameWidgetRunning();
    }

    /** Takes the mouse or lets it go, as things are now (twice a second, and when the controls or the focus change). */
    void check() {
        LorieView v = activity.getLorieView();
        if (v == null) return;
        boolean held = v.hasPointerCapture(), take = wanted();
        if (take) {
            display();
            take = speed.ready();   // (free for the few slow moves that say the speed, once for each display)
        }
        if (!take) {
            if (held && down == 0) v.releasePointerCapture();   // (not in the middle of a drag)
        } else if (!held) {
            if (pressed) return;
            speed.read(activity.getContentResolver());
            v.requestFocus();   // (Android gives a held mouse's events to the view with the focus)
            v.requestPointerCapture();
        } else if (!v.isFocused()) {
            v.requestFocus();
        }
    }

    /** Android gave the mouse, or took it back (another window in front). */
    void changed(boolean held) {
        Log.i("input", held ? "the mouse: held by the game (" + speed.learnedText() + ")" : "the mouse: Android's pointer again");
        if (!held) buttons(0);
    }

    /** An event of the held mouse. */
    boolean event(MotionEvent e) {
        if (e.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {   // (a touchpad used: Android's pointer until the mouse moves)
            mouse = false;
            check();
            return true;
        }
        if (!e.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) return false;
        LorieView v = activity.getLorieView();
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_SCROLL) {
            float h = e.getAxisValue(MotionEvent.AXIS_HSCROLL), s = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            h *= speed.wheel(h, true, e.getEventTime());
            s *= speed.wheel(s, false, e.getEventTime());
            v.sendMouseWheelEvent(-100 * h, -100 * s);   // (as Termux:X11's for the free pointer)
            touch.mouseUsed();
        } else if (a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_UP
                || a == MotionEvent.ACTION_HOVER_MOVE) {   // (a button's own event repeats the move of the one beside it)
            move(v, e);
        } else if (a == MotionEvent.ACTION_BUTTON_PRESS) {
            touch.mouseUsed();
        }
        buttons(e.getButtonState());
        if (pad != null) pad.otherInput();
        return true;
    }

    private void move(LorieView v, MotionEvent e) {
        float dx = 0, dy = 0;
        for (int i = 0; i <= e.getHistorySize(); i++) {
            boolean past = i < e.getHistorySize();
            float cx = past ? e.getHistoricalX(i) : e.getX(), cy = past ? e.getHistoricalY(i) : e.getY();
            float by = speed.pointer(cx, cy, past ? e.getHistoricalEventTime(i) : e.getEventTime());
            dx += cx * by;
            dy += cy * by;
        }
        if (dx == 0 && dy == 0) return;
        Rect on = v.getInputViewport();
        RectF of = v.getInputSourceRect();
        if (on.width() <= 0 || on.height() <= 0) return;
        // ("down" with no button: patch 0021, as it is, without the X server's own acceleration)
        v.sendMouseEvent(dx * of.width() / on.width(), dy * of.height() / on.height(), InputStub.BUTTON_UNDEFINED, true, true);
        touch.mouseMoved(x += dx, y += dy);
    }

    private void buttons(int now) {
        if (now == down) return;
        LorieView v = activity.getLorieView();
        for (int[] b : BUTTONS) {
            if (((now ^ down) & b[0]) != 0) v.sendMouseEvent(0, 0, b[1], (now & b[0]) != 0, true);
        }
        down = now;
    }
}
