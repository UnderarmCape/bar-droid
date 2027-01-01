package com.underarmcape.bardroid;

/** InputMode's rules, a case each (tools/input-mode-test.ps1). */
public final class InputModeTest {
    private static int failed, passed;
    private static void is(String what, Object got, Object want) {
        if (want.equals(got)) { passed++; return; }
        failed++;
        System.out.println("FAIL " + what + ": " + got + ", not " + want);
    }

    private static InputMode at(String first, boolean only, boolean mouse) {
        InputMode m = new InputMode();
        m.begin(first, only, mouse);
        return m;
    }

    /** A mouse moved steadily from now on, 5 px every 10 ms; the time after. */
    private static long move(InputMode m, long now, int steps) {
        for (int i = 0; i < steps; i++) m.mouseMoved(100 + 5 * i, 100, now += 10);
        return now;
    }

    public static void main(String[] args) {
        // what a game starts with
        is("touch first", at("touch", false, false).mode(), "touch");
        is("pad first", at("pad", false, false).mode(), "pad");
        is("a mouse there", at("touch", false, true).mode(), "mouse");
        is("only", at("touch", true, false).mode(), "mouse");
        is("line", at("touch", true, false).line(), "mouse only\n");

        // Kailil's case: a mouse and keyboard in use, hundreds of keys and movements. Nothing may change over.
        InputMode m = at("touch", false, true);
        long now = 100000;
        int changes = 0;
        for (int i = 0; i < 500; i++) {
            if (m.key(now += 30)) changes++;
            if (m.mouseMoved(i * 7 % 900, i * 3 % 400, now += 10)) changes++;
            if (i % 5 == 0 && m.mouseUsed()) changes++;
        }
        is("500 keys and movements: changes", changes, 0);
        is("500 keys and movements", m.mode(), "mouse");

        // keys with a pause between them, after a long quiet time too
        for (int i = 0; i < 20; i++) is("a key every 20 s", m.key(now += 20000), false);

        // a palm on the screen: one and two touches change nothing, a key between them starts the count again
        is("a palm", m.touched(now += 500), false);
        is("a palm again", m.touched(now += 500), false);
        m.key(now += 100);
        is("a third after a key", m.touched(now += 500), false);
        m.mouseUsed();
        is("touches far apart 1", m.touched(now += 500), false);
        is("touches far apart 2", m.touched(now += 7000), false);
        is("touches far apart 3", m.touched(now += 7000), false);
        m.mouseUsed();
        m.touched(now += 300); m.touched(now += 300);
        is("the third tap", m.touched(now += 300), true);
        is("the third tap", m.mode(), "touch");

        // touch in use: a shaken table, and a mouse pushed while fingers are down, change nothing
        now += 5000;
        m.mouseMoved(100, 100, now); m.mouseMoved(103, 100, now += 50); m.mouseMoved(101, 102, now += 50);
        is("a shaken table", m.mode(), "touch");
        for (int i = 0; i < 20; i++) { m.mouseMoved(100 + i, 100, now += 2000); }
        is("slow creeping", m.mode(), "touch");
        m.touched(now);
        now = move(m, now, 20);
        is("moved within a second of a touch", m.mode(), "touch");
        now = move(m, now + 1500, 20);
        is("a real movement", m.mode(), "mouse");

        // touch in use with a keyboard and no mouse: keys bring nothing up or down
        m = at("touch", false, false);
        m.touched(now);
        for (int i = 0; i < 50; i++) is("keys beside touch", m.key(now += 2000), false);
        is("keys beside touch", m.mode(), "touch");
        // a gaming keyboard that says it is a mouse too is no mouse until one is used
        m.devices(false, true);
        is("a keyboard that says mouse", m.key(now += 2000), false);
        m.mouseUsed();
        m.devices(false, true);
        is("its mouse used", m.mouseThere(), true);
        // with a mouse there and touch in use, a key goes to the mouse and keyboard
        m = at("touch", false, false);
        m.touched(now);
        m.devices(true, true);
        is("a key soon after a touch", m.key(now += 200), false);
        is("a key with a mouse there", m.key(now += 2000), true);
        is("a key with a mouse there", m.mode(), "mouse");

        // the mouse's battery: nothing by itself; then the first touch takes over
        m.devices(false, false);
        is("the mouse gone", m.mode(), "mouse");
        is("a key without the mouse", m.key(now += 5000), false);
        is("a touch without the mouse", m.touched(now += 5000), true);

        // a mouse plugged in but fingers used first: at once
        m = at("touch", false, true);
        is("the first touch", m.touched(now), true);

        // the pad: a worn stick does not take the game from the mouse, a button does; three taps or the mouse end it
        m = at("touch", false, true);
        m.mouseUsed();
        is("a drifting stick", m.pad(false), false);
        is("a pad button", m.pad(true), true);
        is("taps on the pad 1", m.touched(now += 100), false);
        is("taps on the pad 2", m.touched(now += 100), false);
        is("taps on the pad 3", m.touched(now += 100), true);
        is("the pad from touch, a light push", m.pad(false), true);
        is("the pad gone", m.padGone(), true);
        is("the pad gone", m.mode(), "touch");
        m.pad(true);
        now = move(m, now + 3000, 10);
        is("the mouse over the pad", m.mode(), "mouse");
        m = at("touch", false, false);
        m.pad(true);
        is("a key over the pad, no mouse", m.key(now += 3000), true);
        is("a key over the pad, no mouse", m.mode(), "touch");

        // mouse and keyboard only: nothing else, ever
        m = at("pad", true, false);
        for (int i = 0; i < 10; i++) {
            is("only: touch", m.touched(now += 100), false);
            is("only: lobby touch", m.touchedLobby(now += 100), false);
            is("only: pad", m.pad(true), false);
            is("only: key", m.key(now += 100), false);
        }
        is("only: pad gone", m.padGone(), false);
        m.devices(false, false);
        is("only", m.mode(), "mouse");
        // switched off: the mouse keeps the game until three taps; on again from touch: at once
        m.devices(true, true);
        m.mouseUsed();
        is("only off", m.setOnly(false), false);
        m.touched(now += 100); m.touched(now += 100);
        is("only off, three taps", m.touched(now += 100), true);
        is("only on again", m.setOnly(true), true);

        // the lobby: no interface to change over, so a finger takes over at once
        m = at("touch", false, true);
        m.mouseUsed();
        is("a finger in the lobby", m.touchedLobby(now += 100), true);

        System.out.println("[inputmode] " + passed + " right, " + failed + " wrong" + (failed == 0 ? ": ALL PASS" : ""));
        System.exit(failed == 0 ? 0 : 1);
    }
}
