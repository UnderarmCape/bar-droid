package com.underarmcape.bardroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.RadioButton;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.shadows.ShadowStatFs;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.Properties;

/**
 * The launcher drawn on the laptop, with no phone and no emulator (Robolectric: Android's own view and drawing code on
 * the JVM; BAR never starts): every page on every screen shape as a picture in build/launcher-pictures, to look at, and
 * what it does checked: the first start downloads by itself, or says why not; the controls picked are kept.
 * tools/launcher-pictures.ps1 runs it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)   // (34 lacks a class the library asks for)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LauncherPicturesTest {
    // A tall phone, the same sideways, a fold's inner screen both ways, a small phone, a nearly square small window
    private static final String[][] SCREENS = {
            { "upright", "w411dp-h891dp-port-420dpi" }, { "sideways", "w891dp-h411dp-land-420dpi" },
            { "unfolded", "w750dp-h832dp-port-420dpi" }, { "unfolded-land", "w832dp-h750dp-land-420dpi" },
            { "small", "w360dp-h640dp-port-xhdpi" }, { "small-sideways", "w640dp-h360dp-land-xhdpi" },
            { "square", "w411dp-h456dp-port-420dpi" },
            { "galaxy", "w360dp-h690dp-port-xxhdpi" } };   // (a Galaxy S between its two bars)
    private static final File OUT = new File(System.getProperty("bardroid.pictures", "build/launcher-pictures"));
    private ActivityController<LauncherActivity> controller;
    private LauncherActivity a;

    private static void set(Class<?> c, String name, Object value) throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }

    private static void service(String status, boolean busy) throws Exception {
        set(GameService.class, "status", status);
        set(GameService.class, "busy", busy);
    }

    private static void installed(boolean yes) throws Exception {
        File f = BarApp.get().paths().stateFile;
        if (!yes) { f.delete(); return; }
        Properties p = new Properties();
        for (String s : Installer.STEPS) p.setProperty(s, "done");
        try (FileOutputStream o = new FileOutputStream(f)) { p.store(o, null); }
    }

    private static void network(int type) {
        ConnectivityManager cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager.class);
        Shadows.shadowOf(cm).setActiveNetworkInfo(type < 0 ? null
                : ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED));
    }

    @Before public void phone() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        service("idle", false);
        set(GameService.class, "exitNote", null);
        set(LauncherActivity.class, "autoDone", false);
        Prefs.mouseOnly = false;
        Prefs.holdMouse = true;
        Prefs.firstInput = InputMode.TOUCH;
        Prefs.inputChosen = false;
        Prefs.advancedSettings = false;
        LauncherActivity.gpu = new File(c.getFilesDir(), "gpu");   // (a Snapdragon phone's GPU is there)
        LauncherActivity.gpu.mkdirs();
        ShadowStatFs.registerStats(c.getFilesDir().getAbsolutePath(), 30_000_000, 20_000_000, 20_000_000);   // (4 KB blocks)
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        mi.totalMem = 11_800_000_000L;
        Shadows.shadowOf(c.getSystemService(ActivityManager.class)).setMemoryInfo(mi);
        network(ConnectivityManager.TYPE_WIFI);
    }

    @After public void close() {
        if (controller != null) controller.pause().stop().destroy();
        controller = null;
    }

    private void open(String qualifiers) {
        close();
        RuntimeEnvironment.setQualifiers(qualifiers);
        controller = Robolectric.buildActivity(LauncherActivity.class).setup();
        a = controller.get();
        settle();
    }

    /** (idleFor: the launcher's own 1.5 s tick runs once) */
    private void settle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private void tick() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1600)); }
    private void tap(int id) { a.findViewById(id).performClick(); settle(); }
    private String text(int id) { return ((TextView) a.findViewById(id)).getText().toString(); }
    private boolean seen(int id) { return a.findViewById(id).isShown(); }

    /** The service start the launcher asked for ("play lobby"), or null. */
    private static String started() {
        Intent i = Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        if (i == null) return null;
        String action = GameService.ACTION_PLAY.equals(i.getAction()) ? "play " : i.getAction() + " ";
        return action + i.getStringExtra(GameService.EXTRA_MODE);
    }

    private void picture(String name) throws Exception { save(a.getWindow().getDecorView(), name); }

    private static void save(View v, String name) throws Exception {
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFF1B1B1B);
        v.draw(c);
        OUT.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(OUT, name + ".png"))) { b.compress(Bitmap.CompressFormat.PNG, 90, o); }
    }

    /** A page's whole length, also what is under its foot. */
    private void whole(int page, String name) throws Exception { save(((ViewGroup) a.findViewById(page)).getChildAt(0), name); }

    /** Words cut off: a button or choice whose text does not fit it. */
    private void fits(View v, String where) {
        if (v.getVisibility() != View.VISIBLE) return;
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) fits(((ViewGroup) v).getChildAt(i), where);
            return;
        }
        if (!(v instanceof android.widget.Button) || v instanceof CheckBox) return;
        TextView t = (TextView) v;
        android.text.Layout l = t.getLayout();
        if (l == null) return;
        assertTrue(where + ": \"" + t.getText() + "\" is higher than its button",
                l.getHeight() + t.getCompoundPaddingTop() + t.getCompoundPaddingBottom() <= t.getHeight() + 2);
        for (String w : t.getText().toString().split(" ")) {
            assertTrue(where + ": \"" + w + "\" is wider than its button", t.getPaint().measureText(w)
                    <= t.getWidth() - t.getCompoundPaddingLeft() - t.getCompoundPaddingRight() + 1);
        }
    }

    @Test public void everyPageOnEveryScreen() throws Exception {
        installed(true);
        for (String[] s : SCREENS) {
            open(s[1]);
            assertNull("an installed BAR starts nothing by itself", started());
            assertEquals("Ready to play", text(R.id.title));
            picture(s[0] + "-home");
            fits(a.findViewById(R.id.launcher), s[0]);
            int[][] pages = { { R.id.btnControls, R.id.pageControls }, { R.id.btnGuide, R.id.pageGuide }, { R.id.btnSettings, R.id.pageSettings } };
            String[] names = { "controls", "guide", "settings" };
            for (int i = 0; i < pages.length; i++) {
                tap(pages[i][0]);
                assertTrue(seen(pages[i][1]));
                picture(s[0] + "-" + names[i]);
                fits(a.findViewById(R.id.launcher), s[0] + " " + names[i]);
                a.getOnBackPressedDispatcher().onBackPressed();
                settle();
                assertTrue("Back goes to the menu", seen(R.id.pageHome));
                assertFalse(a.isFinishing());
            }
        }
    }

    @Test public void guideAndSettingsWhole() throws Exception {
        installed(true);
        open(SCREENS[0][1]);
        tap(R.id.btnGuide);
        whole(R.id.pageGuide, "whole-guide-touch");
        tap(R.id.rbGuidePad);
        whole(R.id.pageGuide, "whole-guide-pad");
        tap(R.id.rbGuideMouse);
        whole(R.id.pageGuide, "whole-guide-mouse");
        tap(R.id.btnBack);
        tap(R.id.btnSettings);
        assertFalse("Simple hides the rest", seen(R.id.cbZink));
        whole(R.id.pageSettings, "whole-settings-simple");
        tap(R.id.rbAdvanced);
        assertTrue("Advanced shows everything", seen(R.id.cbZink));
        whole(R.id.pageSettings, "whole-settings-advanced");
        fits(a.findViewById(R.id.launcher), "advanced");
        assertTrue(Prefs.advancedSettings);
        boolean sound = Prefs.audio;
        tap(R.id.cbAudio);
        assertEquals("a setting is kept as it is changed", !sound, Prefs.audio);
        tap(R.id.cbAudio);
        tap(R.id.rbFps60);
        assertEquals(60, Prefs.fpsCap);
        tap(R.id.rbFps30);
        assertEquals(30, Prefs.fpsCap);
    }

    @Test public void firstStart() throws Exception {
        installed(false);
        open(SCREENS[0][1]);
        assertEquals("the first start downloads BAR and then opens it", "play lobby", started());
        assertNull(started());
        String[][] at = { { "installing", "install rootfs: downloading Debian 20.0 MB / 45.0 MB (12%)" },
                { "installing-game", "install content: downloading BAR's game (45%)" } };
        for (String[] x : at) {
            service(x[1], true);
            tick();
            assertEquals("Installing Beyond All Reason", text(R.id.title));
            assertTrue(seen(R.id.progress) && seen(R.id.btnStop));
            picture("first-" + x[0] + "-upright");
        }
        service("install failed: " + StatusText.installFailure("Unable to resolve host \"github.com\""), false);
        tick();
        assertNull("a failed download waits for the player", started());
        assertEquals("Try again", text(R.id.btnLobby));
        picture("first-failed-upright");
        tap(R.id.btnLobby);
        assertEquals("play lobby", started());
        service("install content: downloading BAR's game (45%)", true);
        for (int i : new int[]{0, 1, 2, 4, 6, 7}) {
            open(SCREENS[i][1]);
            picture("first-installing-" + SCREENS[i][0]);
            View card = a.findViewById(R.id.homeInputs).findViewById(R.id.inputMouse);
            android.graphics.Rect r = new android.graphics.Rect();
            boolean whole = card.getGlobalVisibleRect(r) && r.height() == card.getHeight();
            if (i == 0 || i == 2 || i == 7) assertTrue("how to play is whole during the install, " + SCREENS[i][0] + ": " + r.height() + " of " + card.getHeight(), whole);
            fits(a.findViewById(R.id.launcher), "installing " + SCREENS[i][0]);
        }
    }

    @Test public void firstStartWaits() throws Exception {
        installed(false);
        network(ConnectivityManager.TYPE_MOBILE);
        open(SCREENS[0][1]);
        assertNull("no 4 GB over mobile data unasked", started());
        assertTrue(text(R.id.status), text(R.id.status).contains("mobile data"));
        assertEquals("Download and play", text(R.id.btnLobby));
        fits(a.findViewById(R.id.launcher), "download");
        picture("first-metered-upright");
        network(-1);
        tick();
        assertNull(started());
        assertTrue(text(R.id.status), text(R.id.status).contains("No internet"));
        network(ConnectivityManager.TYPE_WIFI);
        tick();
        assertEquals("Wi-Fi came: it starts", "play lobby", started());
        set(LauncherActivity.class, "autoDone", false);
        LauncherActivity.gpu = new File("nothing");
        open(SCREENS[0][1]);
        assertNull(started());
        assertTrue(text(R.id.status), text(R.id.status).contains("Adreno"));
        picture("first-gpu-upright");
        tap(R.id.btnLobby);
        assertEquals("the player may still", "play lobby", started());
    }

    @Test public void readyWhileAway() throws Exception {
        installed(true);
        for (String mode : new String[]{ "lobby", "skirmish" }) {
            set(GameService.class, "ready", mode);
            open(SCREENS[0][1]);
            assertEquals("the install ended out of sight: back in the launcher it starts", "play " + mode, started());
            assertNull(started());
        }
    }

    @Test public void controls() throws Exception {
        installed(true);
        open(SCREENS[0][1]);
        tap(R.id.btnControls);
        View cards = a.findViewById(R.id.controlInputs);
        assertTrue(cards.findViewById(R.id.inputTouch).isSelected());
        cards.findViewById(R.id.inputMouse).performClick();
        settle();
        assertTrue(Prefs.mouseOnly && ((CheckBox) a.findViewById(R.id.cbMouseOnly)).isChecked());
        assertTrue(a.getSharedPreferences("bardroid", 0).getBoolean("mouseOnly", false));
        picture("controls-mouse-upright");
        tap(R.id.cbMouseOnly);
        assertTrue(!Prefs.mouseOnly && cards.findViewById(R.id.inputTouch).isSelected());
        cards.findViewById(R.id.inputPad).performClick();
        tap(R.id.cbMouseOnly);
        assertTrue(Prefs.mouseOnly);
        tap(R.id.cbMouseOnly);
        assertEquals("the switch off: what was picked before", InputMode.PAD, Prefs.firstInput);
        assertTrue(!Prefs.mouseOnly && cards.findViewById(R.id.inputPad).isSelected());
        assertTrue("games hold the mouse unless switched off", ((CheckBox) a.findViewById(R.id.cbHoldMouse)).isChecked());
        tap(R.id.cbHoldMouse);
        assertTrue(!Prefs.holdMouse && !a.getSharedPreferences("bardroid", 0).getBoolean("holdMouse", true));
        tap(R.id.cbHoldMouse);
        assertTrue(Prefs.holdMouse);
        tap(R.id.btnToGuide);
        assertTrue(seen(R.id.pageGuide) && ((RadioButton) a.findViewById(R.id.rbGuidePad)).isChecked());
    }

    @Test public void aGameRuns() throws Exception {
        installed(true);
        service("running (lobby)", true);
        open(SCREENS[0][1]);
        assertEquals("Return to game", text(R.id.btnLobby));
        picture("running-upright");
        tap(R.id.btnLobby);
        Intent i = Shadows.shadowOf(a).getNextStartedActivity();
        while (i != null && i.getComponent() == null) i = Shadows.shadowOf(a).getNextStartedActivity();   // (the permission's)
        assertNotNull(i);
        assertEquals(GameActivity.class.getName(), i.getComponent().getClassName());
        service("game ended with an error (21)", false);
        set(GameService.class, "exitNote", "BAR's own message: \"invalid GameData received: Unpack failure (vector)\"");
        tick();
        picture("failed-upright");
    }
}
