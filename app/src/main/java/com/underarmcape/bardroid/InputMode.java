package com.underarmcape.bardroid;

/**
 * Which controls the game has now: touch, the gamepad, or a mouse and keyboard. One answer for the whole app and the
 * game's widgets, held until the player really changes over (Kailil, 2027-01-01: "our touch specific controls and UI
 * keep flashing up on screen when pressing keys on the keyboard and doing mouse movements. that needs to not happen").
 * Until then every key press said "keyboard" and every mouse movement "mouse", and the touch dock came and went with
 * them.
 *
 * With the mouse and keyboard the game is BAR as on a PC: bardroid_mode.lua takes every one of the app's widgets out and
 * puts BAR's own back. So changing over costs a second, and must never happen by accident:
 * - a mouse takes over by a button, its wheel or a real movement, not by a table that shakes;
 * - with a mouse, fingers take over by three taps within six seconds with no mouse or key used between them (at once
 *   when no mouse is connected any more, or when nothing was used yet), a gamepad by a button or a stick well pushed;
 * - a key never brings the touch controls up. With fingers in use it changes nothing unless a mouse is there too;
 * - a mouse that goes (its battery, Bluetooth's sleep) changes nothing by itself.
 * "Mouse and keyboard only" ({@link #only}) holds the mouse and keyboard for good: touch and the gamepad are off.
 *
 * Plain Java, tested on the laptop (tools/input-mode-test.ps1). Every method but {@link #mode} on the UI thread; the
 * ones that return a boolean say whether the mode changed.
 */
final class InputMode {
    static final String TOUCH = "touch", PAD = "pad", MOUSE = "mouse";

    static final float MOVE_PX = 12;          // a mouse moved this far ...
    static final long MOVE_MS = 500;          // ... within this long is in use
    static final long AFTER_TOUCH_MS = 1000;  // (not while fingers are on the screen, or just were)
    static final int TAPS = 3;
    static final long TAPS_MS = 6000;

    /** The one the app runs with (GameService begins it, GameActivity and RtsTouch feed it). */
    static final InputMode NOW = new InputMode();

    private volatile String mode = TOUCH;
    private volatile boolean only;
    private boolean used;          // any input since begin()
    private boolean mouseThere;
    private long touchAt = Long.MIN_VALUE / 2;
    private int taps;
    private long tapsFrom;
    private float moveX, moveY, moved;
    private long moveFrom = Long.MIN_VALUE / 2;
    private boolean moveKnown;

    /** The mode now. Any thread. */
    String mode() { return mode; }
    /** The mouse and keyboard have the game. Any thread. */
    boolean mouse() { return MOUSE.equals(mode); }
    /** "Mouse and keyboard only": nothing else is listened to. Any thread. */
    boolean only() { return only; }
    boolean mouseThere() { return mouseThere; }

    /**
     * A lobby or game starts.
     * @param first what the player said they play with (TOUCH or PAD), when no mouse is there
     * @param mouse a mouse is connected
     */
    void begin(String first, boolean only, boolean mouse) {
        this.only = only;
        mouseThere = mouse;
        used = false;
        taps = 0;
        moveKnown = false;
        mode = only || mouse ? MOUSE : PAD.equals(first) ? PAD : TOUCH;
    }

    /** The switch in the launcher or in BAR's settings. Switched off, the mouse keeps the game until something else is used. */
    boolean setOnly(boolean on) {
        only = on;
        return on && to(MOUSE);
    }

    /**
     * The connected devices looked at again.
     * @param mouse one that is a mouse and nothing else
     * @param maybe one that is a mouse among other things (a gaming keyboard says so too): believed once it was used
     */
    void devices(boolean mouse, boolean maybe) {
        mouseThere = mouse || maybe && mouseThere;
    }

    /** The pointer of a real mouse at (x, y), display pixels. */
    boolean mouseMoved(float x, float y, long now) {
        if (!moveKnown || now - moveFrom > MOVE_MS) {
            moveFrom = now;
            moved = 0;
        } else {
            moved += Math.hypot(x - moveX, y - moveY);
        }
        moveKnown = true;
        moveX = x;
        moveY = y;
        if (mouse()) {
            if (moved >= MOVE_PX) { taps = 0; used = true; }
            return false;
        }
        if (moved < MOVE_PX || now - touchAt < AFTER_TOUCH_MS) return false;
        return mouseUsed();
    }

    /** A real mouse's button or wheel. */
    boolean mouseUsed() {
        used = true;
        mouseThere = true;
        taps = 0;
        return to(MOUSE);
    }

    /** A key of a real keyboard (not the phone's buttons, a headset's or the system Back). */
    boolean key(long now) {
        taps = 0;
        if (mouse()) { used = true; return false; }
        if (mouseThere && now - touchAt >= AFTER_TOUCH_MS) { used = true; return to(MOUSE); }
        if (PAD.equals(mode)) { used = true; return to(TOUCH); }
        return false;
    }

    /** A finger comes down. In the mouse's mode only the touch that takes over counts; it does nothing in the game. */
    boolean touched(long now) {
        touchAt = now;
        if (only) return false;
        boolean first = !used;
        used = true;
        if (TOUCH.equals(mode)) return false;
        if (mouse() && (first || !mouseThere)) return to(TOUCH);
        if (taps == 0 || now - tapsFrom > TAPS_MS) { taps = 0; tapsFrom = now; }
        return ++taps >= TAPS && to(TOUCH);
    }

    /** A finger in the lobby, or while a game loads: no widgets to change over, so it takes over at once. */
    boolean touchedLobby(long now) {
        touchAt = now;
        if (only) return false;
        used = true;
        return to(TOUCH);
    }

    /** Fingers still on the screen. */
    void touching(long now) { touchAt = now; }

    /** Taps still needed before touch takes over, for the note at the first one. */
    int tapsLeft() { return Math.max(0, TAPS - taps); }

    /** The gamepad is used; strong: a button, or a stick or trigger well pushed (a worn stick drifts). */
    boolean pad(boolean strong) {
        if (only || mouse() && !strong) return false;
        used = true;
        taps = 0;
        return to(PAD);
    }

    /** The gamepad went. */
    boolean padGone() {
        return PAD.equals(mode) && to(TOUCH);
    }

    private boolean to(String m) {
        taps = 0;
        if (m.equals(mode)) return false;
        mode = m;
        return true;
    }

    /** The line the game's widgets read as they start (LuaUI/Config/bardroid_input.txt), and launch-bar.sh. */
    String line() { return mode + (only ? " only" : "") + "\n"; }
}
