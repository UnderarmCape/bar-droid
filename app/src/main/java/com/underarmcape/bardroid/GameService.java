package com.underarmcape.bardroid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Foreground service that owns the long-running processes: the installer, the X server and the engine
 * (inside proot). Being a foreground service keeps Android from freezing the container while GameActivity
 * (the X display) is in front, and keeps a wake lock so the game is not suspended mid-match.
 */
public class GameService extends Service {
    public static final String ACTION_INSTALL = "bardroid.INSTALL";
    public static final String ACTION_PLAY = "bardroid.PLAY";        // extra "mode": skirmish | lobby | glcheck | shell
    public static final String ACTION_STOP = "bardroid.STOP";
    public static final String EXTRA_MODE = "mode";

    private static final String CHANNEL = "bardroid";
    private static volatile String status = "idle";
    private static volatile boolean busy;
    /** The app is being closed: no more notification updates, no launcher popping up. */
    private static volatile boolean closing;

    private Paths paths;
    private XServer xserver;
    private VirglServer virgl;
    private volatile Proc engine;
    private Installer installer;
    private volatile Updater updater;
    private PowerManager.WakeLock wakeLock;
    private Thread worker;

    public static String status() { return status; }
    public static boolean busy() { return busy; }
    /** BAR is loading: the engine started, the game ("finished loading") or the lobby (its BAR Droid widget) not up yet
     *  (GameActivity's Free memory button). */
    public static boolean loading() { return loading; }
    /** The engine runs for the launcher's GL check, a few seconds with no game: GameActivity shows no Free memory then
     *  (its button stood over the check's black screen, dev phone 2026-11-19). */
    private static volatile boolean glCheck;
    public static boolean glCheck() { return glCheck; }
    /** The shape launch-bar.sh was told at the engine's start (BARDROID_PORTRAIT; null: none yet): LoadPictures. */
    static volatile Boolean startedUpright;
    private static volatile boolean loading;
    /**
     * The loading bar's words and how far it is, as BAR's loading screen has them (luaintro/addons/main.lua: the
     * engine's load messages, "[LoadScreen::SetLoadMessage] text=...", and its stage table), for GameActivity's upright
     * bar: BAR's is a band 60 % of the width there with its words sized by the screen's height, cut off at both ends
     * (Kailil, 2026-11-11: "The words must fit in the loading bar ... make the bar longer").
     */
    public static String loadMessage() { return loadMessage; }
    private static volatile String loadMessage = "";
    /** A game's loading screen is up (the engine made one): not the lobby's first load, which has no bar. */
    public static boolean loadScreen() { return loadScreen; }
    private static volatile boolean loadScreen;
    /** 0..1: the stage's start, moving on through the stage (BAR's own table) while it lasts. */
    public static float loadProgress() {
        float low = loadLow, high = loadHigh;
        float t = (android.os.SystemClock.elapsedRealtime() - loadStageAt) / 8000f;
        return low + (high - low) * Math.max(0f, Math.min(1f, t));
    }
    private static volatile float loadLow, loadHigh;
    private static volatile long loadStageAt;
    private static final String LOAD_MESSAGE = "[LoadScreen::SetLoadMessage] text=\"";
    // (BAR's progressByLastLine, its stage's start and end in %)
    private static final Object[][] LOAD_STAGES = {
            {"Loading Map", 0, 10}, {"Parsing Map Information", 7, 15}, {"Loading GameData Definitions", 10, 20},
            {"Creating QuadField and CEGs", 13, 22}, {"Creating Unit Textures", 16, 25}, {"Creating Sky", 19, 35},
            {"Loading Weapon Definitions", 22, 40}, {"Loading Unit Definitions", 25, 45},
            {"Loading Feature Definitions", 29, 45}, {"Loading Models and Textures", 33, 50},
            {"Loading Map Tiles", 38, 55}, {"Loading Square Textures", 43, 55}, {"Creating Projectile Textures", 48, 60},
            {"Creating Water", 54, 65}, {"PathCosts", 58, 65}, {"[LoadFinalize] finalizing PFS", 62, 65},
            {"Loading LuaRules", 69, 75}, {"Loading LuaUI", 82, 85}, {"Loading Skirmish AIs", 90, 95},
            {"Finalizing", 100, 100}};

    /** An engine output line: a load message for the upright loading bar. */
    static void loadLine(String line) {
        int at = line.indexOf(LOAD_MESSAGE);
        if (at < 0) return;
        String text = line.substring(at + LOAD_MESSAGE.length());
        int end = text.lastIndexOf('"');
        if (end >= 0) text = text.substring(0, end);
        loadMessage = text;
        for (Object[] s : LOAD_STAGES) {
            if (text.startsWith((String) s[0])) {
                loadLow = (Integer) s[1] / 100f;
                loadHigh = (Integer) s[2] / 100f;
                loadStageAt = android.os.SystemClock.elapsedRealtime();
                break;
            }
        }
    }

    /**
     * Joining a game hosted elsewhere: the engine's pre-game screen, "Waiting for server response" (Kailil, 2026-11-11,
     * an online game joined upright: "the loading screen there is not mobile formatted. Also free memory button should be
     * here too"), from the engine's "[CPreGame] using server IP" (not this phone's own server: a local game's pre-game
     * is over in a moment) to its loading screen. The server's address; whether the game's data has come (then the
     * engine checks its files and loads).
     */
    public static boolean preGame() { return preGameHost != null; }
    public static String preGameHost() { String h = preGameHost; return h == null ? "" : h; }
    public static boolean preGameData() { return preGameData; }
    private static volatile String preGameHost;
    private static volatile boolean preGameData;

    private static void loadReset(boolean screen) {
        preGameHost = null;
        preGameData = false;
        loadScreen = screen;
        loadMessage = "";
        loadLow = loadHigh = 0f;
        loadStageAt = android.os.SystemClock.elapsedRealtime();
    }
    /** This game was closed by the app after the GPU driver's fault (DriverWatch): its end is no low-memory kill. */
    private volatile boolean driverLost;
    /** Why the last game ended when the player did not end it (the launcher shows it); null: nothing to say. */
    public static String exitNote() { return exitNote; }
    private static volatile String exitNote;
    /** ApplicationExitInfo's REASON_ numbers in words (0 to 16, Android 11 to 13). */
    private static final String[] EXIT_REASONS = { "reason unknown", "the app exited", "a signal", "low memory", "a crash",
            "a native crash", "not responding", "start-up failed", "a permission changed", "too many resources used",
            "force stopped", "stopped by the user", "a process it needs ended", "another reason", "frozen",
            "the app was turned off", "an app update" };

    /** (how to close the other apps, not only that: an app may not close them itself, Android 14+) */
    private static String lowMemoryNote(android.content.Context c) {
        boolean galaxy = "samsung".equalsIgnoreCase(android.os.Build.MANUFACTURER);
        // (what happened, then on a line of its own what to do: the launcher shows that line as an explanation, smaller
        // and grey; four amber lines read as one long warning, dev phone 2026-11-11)
        return "Android closed the game: the phone ran out of memory.\nClose the other apps (Recents, Close all"
                + (galaxy ? "; or Settings, Device care, Memory, Clean now" : "") + ") and try again"
                + (LauncherActivity.lowRam(c) ? " (an 8 GB phone has little to spare in a game)." : ".");
    }

    /**
     * At the app's start (Android 11+): Android ended the app's last process for lack of memory while it was in front,
     * as on an 8 GB phone when the game loads, where the app goes with the engine (2026-10-29: the player only saw the
     * app start again). The launcher says so, once per such end. True when there is something to say.
     */
    private static boolean exitLogged;
    static boolean noteLowMemoryExit(android.content.Context c) {
        if (android.os.Build.VERSION.SDK_INT < 30 || busy) return false;
        android.app.ActivityManager am = c.getSystemService(android.app.ActivityManager.class);
        if (am == null) return false;
        java.util.List<android.app.ApplicationExitInfo> exits;
        try { exits = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 1); } catch (Exception e) { return false; }
        if (exits.isEmpty()) return false;
        android.app.ApplicationExitInfo e = exits.get(0);
        if (!exitLogged) {   // (once per process: how the app's last run ended, for the shared logs)
            exitLogged = true;
            int r = e.getReason();   // (the cause in words for the launcher's log box; Android's own words in the shared logs)
            // (", in the background": the app idle there, no game running; "(low memory)" alone read as a game killed in a
            // review of the Fold7's log, 2026-11-17: the app had been left in the background for seven minutes)
            boolean behind = e.getImportance() > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE;
            Log.i("app", "the last run ended " + new java.text.SimpleDateFormat("MMM d HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date(e.getTimestamp())) + " (" + (r >= 0 && r < EXIT_REASONS.length ? EXIT_REASONS[r] : "reason " + r)
                    + (behind ? ", in the background" : "")
                    + ")");   // (in brackets: "09:08:08: force stopped" read as a fourth number of the time, dev phone 2026-11-12)
            Log.detail("app", "the last run's exit: " + e.getDescription() + "; reason " + r + ", importance " + e.getImportance());
        }
        if (e.getReason() != android.app.ApplicationExitInfo.REASON_LOW_MEMORY
                || e.getImportance() > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                || e.getTimestamp() <= Prefs.lowMemoryExitSeen(c)) return false;
        Prefs.setLowMemoryExitSeen(c, e.getTimestamp());
        exitNote = lowMemoryNote(c);
        Log.i("app", "the last run ended for lack of memory (importance " + e.getImportance() + "): " + exitNote.replace('\n', ' '));
        return true;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /**
     * Swiping the game away in the recent-apps screen closes the app, like Stop in the notification. Android also
     * reports tasks the app removes itself (StartActivity handing over to the game): only the game's task counts, and
     * not once the app has closed the game's screen itself (closeDisplay, a game that ended): that read "game removed
     * from recent apps" after every game and turned its result into "stopped" (a failed lobby's launcher said
     * "Ready", dev phone, 2026-11-03).
     */
    private volatile boolean displayClosedByApp;
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        android.content.ComponentName c = rootIntent != null ? rootIntent.getComponent() : null;
        if (c != null && GameActivity.class.getName().equals(c.getClassName()) && !displayClosedByApp) {
            Log.i("svc", "game removed from recent apps: closing");
            closing = true;
            closeGently();
        }
        super.onTaskRemoved(rootIntent);
    }

    /**
     * How long the player's Stop or swipe waits for the engine's own quit before the kill (Proc.endEngine): a 2-minute
     * skirmish took 7.7 s on the dev phone (BAR's quit dialog's second ask 1 s in, its Lua and the rest ~5 s, 2026-11-18);
     * a long game's replay is compressed as it ends too. Nothing is on the screen meanwhile.
     */
    private static final long ENGINE_QUIT_MS = 20000;
    /** After that, how long launch-bar.sh has to end by itself (its checks and the infolog's copy: well under a second). */
    private static final long SCRIPT_END_MS = 5000;

    /**
     * The player's Stop or swipe: the engine asked to quit first, so the game's replay is written (Proc.endEngine; a
     * killed game left an empty one, the Fold7 2026-11-18), then everything stopped as before. Off the main thread: the
     * wait is up to ENGINE_QUIT_MS.
     */
    private volatile boolean closingGently;
    /** The engine plays a replay (its "ReadDataFromDemo"), not a game it records ("recording demo to"). */
    private static volatile boolean playingReplay;
    /** A replay plays (the launcher's status, as the notification's title says it). */
    static boolean playingReplay() { return playingReplay; }
    /** A game records its replay ("recording demo to"); not in BAR's lobby with no game (its widget's load clears it). */
    private volatile boolean recording;
    /** A game or replay loaded in this engine ("creating LoadScreen") and not left: the lobby's games end with the
     *  engine's "[SpringApp::Reload]" back to its menu, which stays loaded (no "[LuaMenu] Loading" again; dev phone,
     *  a skirmish started from the lobby and left by Leave Battle, 2026-11-19). The notification's title. */
    private static volatile boolean inGame;
    /** A game or replay loaded in the engine and not left (the launcher's status, as the notification's title). */
    static boolean inGame() { return inGame; }
    /** When the game (or the lobby) last finished loading, epoch ms; 0 while loading: the notification's running time. */
    private volatile long upSince;
    /** The map the exit record's state summary names (ExitRecord.summary; play() clears it): set once per map. */
    private volatile String summaryMap;
    private void closeGently() {
        // (a second Stop meanwhile: one quit is on its way; a third SIGTERM after the engine has shut SDL down ends it
        // at once)
        if (closingGently) return;
        closingGently = true;
        // (the launcher said "Skirmish running" for the 5 s of the quit, BAR's quit dialog flashing in its picture-in-
        // picture: the Stop looked untaken; dev phone 2026-11-18)
        if (!Proc.enginePids().isEmpty()) {
            // (still loading: no game in it yet, its replay a header only; "saving the replay" over the loading screen,
            // dev phone 2026-11-18; and no quit waited for, below)
            // (and in BAR's lobby with no game: nothing recorded, so no replay to save)
            setStatus(loading || playingReplay || !recording ? "closing" : "closing: saving the replay");
            // (setStatus leaves the notification once closing: it said "Skirmish running", Stop and all, for the
            // quit's seconds after a swipe or a Stop; dev phone 2026-11-18)
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(1, notification(status));
        }
        // (still loading: stopped at once, as before. The engine's quit waits for the loading's end, nothing to keep yet:
        // a Stop over the loading screen took 10 s once and ran past the 20 s another time, a first start after an
        // install; dev phone 2026-11-18)
        boolean whileLoading = loading;
        Thread t = new Thread(() -> {
            try {
                boolean quit = !whileLoading && Proc.endEngine(ENGINE_QUIT_MS);
                // (and launch-bar.sh after the engine, its last seconds: the app's widgets' error lines to the launcher, the
                // infolog's copy into logs/ for Share logs; killed with the engine, the Fold7's newest copy was of 11-10,
                // every game since closed by a swipe or Stop; dev phone 2026-11-18)
                Proc e = engine;
                long until = android.os.SystemClock.elapsedRealtime() + SCRIPT_END_MS;
                while (quit && e != null && e.isAlive() && android.os.SystemClock.elapsedRealtime() < until) {
                    try { Thread.sleep(100); } catch (InterruptedException x) { Thread.currentThread().interrupt(); break; }
                }
                if (quit && e != null) Log.i("svc", e.isAlive() ? "launch-bar.sh still running: stopped" : "launch-bar.sh ended after the engine");
                stopEverything();
                close();
            } finally {
                closingGently = false;
            }
        }, "svc-close");
        t.start();
    }

    /**
     * After the GPU driver's refusal (DriverWatch), the game's own widget watched through its hover file (written at
     * least every 2 s while a game runs): silent DriverWatch.STALL_MS, the main thread is stuck and the game is closed
     * then, not at BAR's watchdog 22 s later. A refusal with no game widget answering (loading) leaves it to the
     * watchdog.
     */
    private void watchDriverStall(DriverWatch driver) {
        java.io.File hover = new java.io.File(paths.bar, "LuaUI/Config/bardroid_hover.txt");
        boolean widget = System.currentTimeMillis() - hover.lastModified() <= 3000;
        Log.i("svc", "the GPU driver refused a submit" + (widget
                ? ": closing the game if its widget stays silent" : " (no game widget answering): BAR's watchdog decides"));
        if (!widget) return;
        Thread t = new Thread(() -> {
            while (!driver.lost() && !driver.ended() && !Proc.enginePids().isEmpty()) {
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                if (driver.stalled(true, System.currentTimeMillis() - hover.lastModified())) {
                    driverLost = true;
                    Log.e("svc", "the GPU driver refused the game's graphics and its widget stopped answering: closing it");
                    HangDump.dump();   // (where its threads were stuck: no watchdog line comes before this close)
                    Proc.killAll();
                    return;
                }
            }
        }, "svc-driver-stall");
        t.setDaemon(true);
        t.start();
    }

    /** Ends this foreground service and its notification. */
    private void close() {
        closing = true;
        stopForeground(STOP_FOREGROUND_REMOVE);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(1);
        stopSelf();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        paths = BarApp.get().paths();
        xserver = new XServer(paths);
        virgl = new VirglServer(paths);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        String mode = intent != null && intent.getStringExtra(EXTRA_MODE) != null ? intent.getStringExtra(EXTRA_MODE) : "skirmish";
        if (!busy) closing = false;
        // what is starting, before the notification goes up (it read "Idle", then the launcher "Installed, idle", for a
        // second or two after Play: the last game's word; dev phone, 2026-11-03)
        if (!busy && ACTION_PLAY.equals(action)) setStatus("starting (" + mode + ")");
        else if (!busy && ACTION_INSTALL.equals(action)) setStatus("installing");
        startForeground(1, notification(status));
        if (ACTION_STOP.equals(action)) { closing = true; closeGently(); return START_NOT_STICKY; }
        if (busy) { Log.i("svc", "busy; ignoring " + action); return START_NOT_STICKY; }
        // (Install / Update ends the service and its notification as a game does: they stayed up, "Installed" or "Install
        // failed: ...", until Stop; release overhaul audit, 2026-11-21. A Stop meanwhile closes through closeGently.)
        if (ACTION_INSTALL.equals(action)) runAsync(() -> { install(); if (!closing) close(); });
        else if (ACTION_PLAY.equals(action)) runAsync(() -> play(mode));
        return START_NOT_STICKY;
    }

    private void runAsync(Runnable r) {
        busy = true;
        acquireWakeLock();
        worker = new Thread(() -> {
            try { r.run(); }
            finally { busy = false; releaseWakeLock(); }
        }, "bardroid-worker");
        worker.start();
    }

    private void install() { install(true); }

    /**
     * The install's steps, and with updateBar BAR's own update too (Install / Update, and a first install: with automatic
     * updates off too). A start that only fetches a step an app update added (a newer Mesa) leaves BAR to its own check
     * (play): it forced an online update at every start until the new Mesa came, 30 s waits offline (review 2026-11-16).
     */
    private void install(boolean updateBar) {
        setStatus("installing");
        installer = new Installer(this, paths);
        try {
            installer.installAll((step, detail, pct) -> setStatus("install " + step + ": " + detail + (pct >= 0 ? " (" + pct + "%)" : "")));
            if (updateBar) update(true);
            setStatus("installed");
        } catch (InterruptedException e) {
            setStatus("install stopped");
            Thread.currentThread().interrupt();   // (the start that called it stops too: play)
        } catch (Exception e) {
            Log.e("install", "failed", e);
            // (the player's own Stop cuts the download: "install stopped", not a failure; and a failure in plain words
            // with what to do, StatusText.installFailure; release overhaul audit, 2026-11-21)
            setStatus(closing ? "install stopped" : "install failed: " + StatusText.installFailure(e.getMessage()));
        }
    }

    /** BAR's PC launcher's update, then the Android layer on top (docs/UPDATES.md); its status shows on the splash. */
    private Updater update(boolean online) throws InterruptedException {
        Updater u = updater = new Updater(paths);
        // (a Stop before this updater existed cancelled nothing: its check ran on after the service had gone, the
        // network's requests and a download with it; release overhaul audit, 2026-11-21)
        if (closing || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        u.check(online, detail -> setStatus("update: " + detail));
        return u;
    }

    /** The downloaded maps kept under the launcher's limit (MapStore): before an engine starts, never under one. */
    private void pruneMaps(String keep) {
        try {   // (with or without a limit: MapStore.dropCutDownloads)
            for (String gone : MapStore.dropCutDownloads(paths.bar)) Log.i("maps", "a cut-off map download removed: " + gone);
        } catch (RuntimeException e) {
            Log.e("maps", "cut-off downloads", e);
        }
        if (Prefs.mapCapMb <= 0) return;
        try {
            for (String gone : MapStore.prune(paths.bar, (long) Prefs.mapCapMb << 20, keep)) {
                Log.i("maps", "over " + Prefs.mapCapMb + " MB of maps: removed " + gone);
            }
        } catch (RuntimeException e) {
            Log.e("maps", "map storage", e);
        }
    }

    private static volatile String ready;
    /** BAR's first install ended with the launcher out of sight: what was to start after it ("lobby"), once. Else null. */
    static String takeReady() {
        String r = ready;
        ready = null;
        return busy ? null : r;
    }

    private void sayReady(String mode) {
        ready = mode;
        Log.i("svc", "installed with the launcher out of sight: the player starts BAR");
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.notify(READY_ID, new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.ready_title)).setContentText(getString(R.string.ready_text))
                .setContentIntent(PendingIntent.getActivity(this, 3, new Intent(this, LauncherActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true).build());
    }
    private static final int READY_ID = 2;

    private void play(String mode) {
        ready = null;
        NotificationManager notes = getSystemService(NotificationManager.class);
        if (notes != null) notes.cancel(READY_ID);
        updater = null;
        exitNote = null;
        summaryMap = null;
        // (for the process's exit record if it dies in this game: what ran, on which map, the screen; ExitRecord)
        ExitRecord.summary(this, mode + ", map " + ("skirmish".equals(mode) ? Prefs.mapName : "?") + ", screen "
                + ExitRecord.screen(this));
        Installer inst = new Installer(this, paths);
        if ((!inst.isInstalled() || inst.mesaOutdated()) && !"shell".equals(mode)) {
            // A first install, or a step an app update added or changed (e.g. a newer Mesa: fetched when it can be, the
            // installed one running meanwhile): run what is missing.
            boolean first = !inst.isInstalled();
            install(first);
            inst = new Installer(this, paths);
            // (Stop during it ends the start: the older Mesa still counts as installed, and the game went on after Stop,
            // the service already gone; review 2026-11-16)
            if (closing || Thread.currentThread().isInterrupted()) return;   // (Stop: closeGently closes)
            if (!inst.isInstalled()) { close(); return; }   // (the install failed: its words stay, the service goes)
            // (a first install's ~12 minutes are spent in other apps or with the screen off, where Android opens no
            // screen for an app: BAR ran behind them with nothing to see. Said instead; the launcher starts it once it is
            // in front again, the notification and the icon too)
            if (first && ("lobby".equals(mode) || "skirmish".equals(mode)) && !LauncherActivity.shown) { sayReady(mode); close(); return; }
        }
        boolean showLauncher = true;
        try {
            inst.refreshHostFiles();                        // scripts/assets of this app version
            boolean bench = "bench".equals(mode);
            try { inst.removeGamepadGame(); }   // (v0.8.5's game, out of the app since 2026-11-06: one installed earlier goes)
            catch (java.io.IOException e) { Log.e("svc", "the controller game's files", e); }
            inst.slimContainer((step, detail, percent) -> setStatus("container: making room"));
            Updater up = "lobby".equals(mode) || "skirmish".equals(mode) ? update(Prefs.autoUpdate) : null;
            // (the map by its exact name before the start script: Installer.exactMapName)
            String exactMap = "skirmish".equals(mode) ? Installer.exactMapName(paths.bar, Prefs.mapName) : null;
            if (exactMap != null && !exactMap.equals(Prefs.mapName)) {
                Log.i("svc", "the map \"" + Prefs.mapName + "\" is \"" + exactMap + "\": started by that name");
                Prefs.mapName = exactMap;
                Prefs.save(this);
            }
            // (the controls this start begins with: launch-bar.sh and bardroid_mode.lua read them. On the UI thread, as all
            // of InputMode, and waited for)
            java.util.concurrent.CountDownLatch began = new java.util.concurrent.CountDownLatch(1);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                // (a benchmark always the phone's way: its runs compare)
                InputMode.NOW.begin(!bench && ControllerBridge.anyPad() ? Prefs.firstInput : InputMode.TOUCH,
                        !bench && Prefs.mouseOnly, !bench && ControllerBridge.anyMouse(false));
                began.countDown();
            });
            began.await(5, java.util.concurrent.TimeUnit.SECONDS);
            Log.i("input", "controls at the start: " + InputMode.NOW.line().trim());
            RtsTouch.writeInputFile(new java.io.File(paths.bar, "LuaUI/Config/bardroid_input.txt"),
                    InputMode.NOW.line().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            inst.writeGameFiles();                          // refresh settings + start script
            if (up != null) up.applyLauncherSettings();
            // The benchmark (BAR's "Benchmark BAR" scenario, unattended) runs what is installed, no update first, so
            // runs compare; its map comes once from BAR's servers. So does a skirmish's: the launcher's map setting is
            // free text, and without its map the engine ends in 2 s (an 8 GB phone plays the benchmark's map by default,
            // Prefs.mapName, also where the first install fetched the bigger one).
            String map = bench ? Installer.BENCH_MAP : "skirmish".equals(mode) ? Prefs.mapName : null;
            pruneMaps(map != null ? map : Prefs.mapName);
            if (map != null && !inst.hasMap(map)) {
                setStatus((bench ? "benchmark" : "skirmish") + ": downloading " + map);
                int got = new Proot(paths).runScript("bench:map", "/opt/bardroid/setup-container.sh", new HashMap<>(),
                        java.util.Arrays.asList("map", map, Prefs.engineVersion));
                if (got != 0) {
                    exitNote = "Map \"" + map + "\" is not on the phone and did not download: check its name at Map"
                            + " (skirmish) below, and the connection.";
                    Log.i("svc", exitNote);
                    setStatus("no map");
                    return;
                }
            }
            setStatus("starting X server");
            xserver.start();
            if (!xserver.waitForSocket(15000)) { setStatus("X server did not start (see log)"); xserver.stop(); return; }
            if ("virpipe".equals(Prefs.mesaDriver)) {
                setStatus("starting GPU server (virgl)");
                virgl.start();
                if (!virgl.waitForSocket(10000)) { setStatus("virgl server did not start (see log)"); return; }
            }
            // Bring the display up (a hidden flag left by the last game screen must not hide this one)
            //noinspection ResultOfMethodCallIgnored
            paths.hiddenFlag().delete();
            //noinspection ResultOfMethodCallIgnored
            paths.floatingFlag().delete();
            //noinspection ResultOfMethodCallIgnored
            paths.catchupFlag().delete();
            //noinspection ResultOfMethodCallIgnored
            new java.io.File(paths.bar, "LuaUI/Config/bardroid_catchup.txt").delete();
            Intent ui = new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            displayClosedByApp = false;
            startActivity(ui);

            setStatus("launching engine (" + mode + ")");
            glCheck = "glcheck".equals(mode);
            boolean upright = Prefs.startsUpright(this);   // (turning with the phone: as it is held now)
            startedUpright = upright;
            SplashPicture.write(this, paths.bar, Prefs.engineVersion, upright);   // (launch-bar.sh: SplashScreenDir)
            Map<String, String> env = new HashMap<>();
            env.put("ENGINE_VER", Prefs.engineVersion);
            env.put("MODE", mode);
            env.put("DISPLAY", ":0");
            env.put("LOBBY_TAG", Prefs.lobbyTag);
            Prefs.putGpuEnv(env);
            env.put("BARDROID_AUDIO", Prefs.audio ? "1" : "0");
            env.put("BARDROID_PHONE_ENGINE", Prefs.phoneEngine ? "1" : "0");   // (launch-bar.sh; the launcher's Phone engine)
            env.put("BARDROID_PORTRAIT", upright ? "1" : "0");   // (launch-bar.sh: BAR's loading tips off upright)
            env.put("BARDROID_LAND_DOCK", Prefs.landDock ? "1" : "0");   // (launch-bar.sh: the touch dock sideways)
            env.put("BARDROID_INPUT", InputMode.NOW.mode());   // (launch-bar.sh: with the mouse, BAR as on a PC)
            env.put("BARDROID_DEV", Prefs.developer(this) ? "1" : "0");   // (launch-bar.sh: dev-env.sh and dev-springsettings.cfg)
            env.put("BARDROID_FPS", Prefs.EMULATOR_BUILD ? "0" : String.valueOf(Prefs.fpsCap));   // libbardroid_pace.so; 0 = none
            // (the explicit Present fence is for the phone's lfdevs Mesa on KGSL; the emulator's virgl keeps Mesa's own path)
            if (Prefs.EMULATOR_BUILD) env.put("BARDROID_PRESENT_FENCE", "0");
            Proot proot = new Proot(paths);
            List<String> cmd = new ArrayList<>();
            cmd.add("/bin/bash"); cmd.add("/opt/bardroid/launch-bar.sh");
            long started;
            int rc;
            LobbyBridge bridge = null;
            LobbyBridge.removeConnectionFile(paths);
            if ("lobby".equals(mode) && Prefs.lobbyBridge) {
                bridge = new LobbyBridge(this, paths);
                try { bridge.start(); } catch (Exception e) { Log.e("svc", "lobby bridge not started", e); bridge = null; }
            }
            try {
                for (boolean again = false; ; again = true) {
                    env.put("ENGINE_VER", Prefs.engineVersion);
                    AudioPump audio = Prefs.audio ? new AudioPump(new java.io.File(paths.rootfsTmp, "bardroid-audio.fifo")) : null;
                    if (audio != null) audio.start();
                    // Stopped in every case: a pump left behind (Stop, a failed start) would read the next game's
                    // FIFO too and take half of its sound.
                    try {
                        loadReset(false);
                        loading = true;
                        upSince = 0;
                        playingReplay = false;
                        recording = false;
                        inGame = false;
                        DriverWatch[] driver = { new DriverWatch() };   // (one a game: a fresh one at a game's end, below)
                        driverLost = false;
                        boolean[] hangLogged = {false}, stallWatched = {false};
                        engine = new Proc("engine").start(proot.command(env, cmd), proot.hostEnv(), paths.filesDir, line -> {
                            // (a player's chat, "[t=...][f=...] <name> words", is none of the engine's own lines read below:
                            // typed in a game, "[SpringApp::Reload]" ended it in the app's eyes, a "[CPreGame] using client
                            // IP" line made it a join; online anyone's words reach this log. StatusText.isChat, 2026-11-20)
                            if (StatusText.isChat(line)) return;
                            // (BAR's watchdog: where the engine is stuck, from the kernel's side; once a game, HangDump)
                            if (!hangLogged[0] && DriverWatch.isHang(line)) {   // (BAR's own line, not a chat's words)
                                hangLogged[0] = true;
                                // (after the driver's refusal this same line closes the game, below: read first, here,
                                // or the threads are gone when read, every one "? | ? | ? | ?"; dev phone 2026-11-19)
                                if (driver[0].refused()) HangDump.dump(); else HangDump.dumpAsync();
                            }
                            // (a replay watched records nothing: the quit's status says no "saving the replay" then)
                            if (line.contains("ReadDataFromDemo")) playingReplay = true;
                            else if (line.contains("recording demo to")) { playingReplay = false; recording = true; }
                            // (back in BAR's lobby, its menu loaded again: no game recording)
                            if (line.contains("[LuaMenu] Loading") && line.contains("BAR Droid lobby touch")) recording = false;
                            // (a game the lobby started, left: the engine back to the lobby's menu, which stays loaded;
                            // nothing recording there, the notification "Lobby running" again, its time from now)
                            // (and nothing loads there, whatever the game's log said: an online game joined on the
                            // Fold7 logged no "finished loading", and its loading screen's Free memory, bar and tip
                            // came up over the lobby once the game was left, 2026-11-19)
                            if (inGame && line.contains("[SpringApp::Reload]")) {
                                inGame = false;
                                recording = false;
                                playingReplay = false;
                                if (loading) Log.i("svc", "the game left while counted as loading: not loading now");
                                loading = false;
                                loadReset(false);
                                upSince = System.currentTimeMillis();
                                // (the GPU driver's watch was that game's: a refusal it got past closed the lobby 8 s
                                // later as a fault, the lobby writing no hover file; a fresh watch for the next game)
                                driver[0].end();
                                driver[0] = new DriverWatch();
                                stallWatched[0] = false;
                                hangLogged[0] = false;
                                Log.i("svc", "the game ended: back in the lobby");
                                refreshNotification();
                            }
                            // (or a game's first frame, "[f=0000000]" on: the game is up, should no "finished loading"
                            // come, as in the online game above; that one never started, the Reload's case)
                            if (loading && (line.contains("finished loading") || line.contains("BAR Droid lobby touch")
                                    || (inGame && line.contains("][f=") && !line.contains("][f=-")))) {
                                loading = false;
                                upSince = System.currentTimeMillis();
                                Log.i("svc", "loaded (the loading screen's Free memory button goes)");
                                refreshNotification();
                            }
                            // (joining a game hosted elsewhere: the pre-game screen, GameActivity's upright version of it)
                            String server = StatusText.preGameServer(line);
                            if (server != null) {
                                preGameHost = server;
                                preGameData = false;
                                Log.i("svc", "joining a game hosted elsewhere: the pre-game screen until it loads");
                            } else if (preGameHost != null && line.contains("[PreGame::GameDataReceived]")) {
                                preGameData = true;
                            } else if (preGameHost != null && (line.contains("BAR Droid lobby touch")
                                    || line.contains("server connection timeout"))) {
                                // (the join failed: back in the lobby, or the engine's own word on it shows)
                                preGameHost = null;
                                Log.i("svc", "the join ended before the game loaded: the engine's screen again");
                            }
                            // (a game the lobby starts loads in the same engine: loading again, the Free memory button,
                            // the upright tip and bar with it; before, only the engine's first load had them, Kailil,
                            // 2026-11-11: "Allow free memory button in this loading menu too")
                            if (line.contains("creating LoadScreen")) {
                                boolean was = loading;
                                if (!was) Log.i("svc", "a game loads (from the lobby): the loading screen's buttons again");
                                loadReset(true);
                                loading = true;
                                inGame = true;
                                upSince = 0;
                                refreshNotification();   // ("Game loading" from the lobby; was it loading already)
                            }
                            if (loading) loadLine(line);
                            // (a replay that ends before its game began: its game closed by force before the engine
                            // wrote any of it, the file its start script only; the lobby lists it "time unknown", and it
                            // loaded to a still, empty map without a word, dev phone 2026-11-17: said on the screen)
                            if (line.contains("End of demo reached") && line.contains("[f=-000001]")) {
                                Log.i("svc", "a replay with no game in it: said on the screen");
                                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                                        android.widget.Toast.makeText(getApplicationContext(),
                                                "This replay is empty (cut off before its game began): tap Lobby to go back",
                                                android.widget.Toast.LENGTH_LONG).show());
                            }
                            // (the map a game loads on: its last use, for the map storage limit, MapStore)
                            String mapFile = MapStore.usedIn(line);
                            if (mapFile != null) {
                                MapStore.markUsed(paths.bar, mapFile);
                                // (the engine's own archives, springcontent.sdz and the like, are no map; a load names
                                // its map ~10 times: the summary once)
                                if (!mapFile.equals(summaryMap) && new java.io.File(new java.io.File(paths.bar, "maps"), mapFile).isFile()) {
                                    summaryMap = mapFile;
                                    ExitRecord.summary(GameService.this, "game, map " + mapFile + ", screen "
                                            + ExitRecord.screen(GameService.this));
                                }
                            }
                            // (the GPU driver's rare fault freezes the game for good: closed, and the launcher says why)
                            if (driver[0].onLine(line)) {
                                driverLost = true;
                                Log.e("svc", "the GPU driver refused the game's graphics and the game stopped responding: closing it");
                                Proc.killAll();
                            }
                            // (or sooner, the game's widget silent after the refusal: DriverWatch.stalled)
                            if (!stallWatched[0] && driver[0].refused()) {
                                stallWatched[0] = true;
                                watchDriverStall(driver[0]);
                            }
                        });
                        setStatus("running (" + mode + ")");
                        started = android.os.SystemClock.elapsedRealtime();
                        PerfLog perf = new PerfLog(this);
                        perf.start();
                        try { rc = engine.waitFor(); } finally { perf.stop(); }
                    } finally {
                        loading = false;
                        preGameHost = null;
                        if (audio != null) audio.stop();
                    }
                    Log.i("svc", "engine exited (" + rc + ")");   // (tools/phone-bench.ps1, phone-memory.ps1 read this line)
                    // (Stop's own kill is no error: it read "game ended with an error (137)" after the player's Stop)
                    // (closed by the app after the GPU driver's fault: the note under it says why, not "error (137): the log")
                    // (a SIGKILL from outside, Android's low-memory killer: its note says so; "error (137)" over it read
                    // as an error of the game's, and Android ending the whole app shows "Ready" with the same note,
                    // dev phone 2026-11-11)
                    setStatus(closing ? "stopped" : rc == 0 || driverLost || rc == 137 ? "game ended" : "game ended with an error (" + rc + ")");
                    String fatal = rc != 0 && !closing && !driverLost && rc != 137 ? engineFatal(paths) : null;
                    String coded = rc != 0 && !closing && !driverLost && fatal == null ? StatusText.exitCodeNote(rc) : null;
                    if (driverLost) {
                        exitNote = DriverWatch.note();
                        Log.i("svc", exitNote);
                    } else if (fatal != null) {   // (the engine's own message box, which the phone never shows)
                        exitNote = StatusText.engineFatalNote(fatal);
                        Log.i("svc", exitNote);
                    } else if (coded != null) {   // (an exit code of the engine's own, without a message)
                        exitNote = coded;
                        Log.i("svc", exitNote);
                    } else if (rc == 137 && !closing) {
                        // SIGKILL from outside: Android's low-memory killer (Stop and a game swiped away set closing
                        // first). Without a word the player only saw the launcher come back (an 8 GB phone, 2026-10-29).
                        exitNote = lowMemoryNote(this);
                        Log.i("svc", exitNote.replace('\n', ' '));
                    }
                    if (up != null && closing) {   // (the player's Stop or swipe: a set that ran is kept, Updater)
                        try { up.closedByPlayer(android.os.SystemClock.elapsedRealtime() - started); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        catch (RuntimeException e) { Log.e("update", "closed game not judged: " + e); }
                    }
                    if (up == null || closing) break;
                    // The first start of a BAR update failed fast: once more on the last good version, same display.
                    Updater.Result r = up.launchEnded(rc, android.os.SystemClock.elapsedRealtime() - started);
                    if (again || r != Updater.Result.ROLLED_BACK) break;
                    setStatus("BAR update failed to start: back to engine " + Prefs.engineVersion);
                    inst.writeGameFiles();
                    up.applyLauncherSettings();
                }
            } finally {
                if (bridge != null) bridge.stop();
            }
            if ("glcheck".equals(mode)) {   // (its answer was only in the log box at the bottom: the launcher says it)
                exitNote = glCheckNote(paths, started);
                Log.i("svc", exitNote);
            } else if ("bench".equals(mode) && !closing && rc == 0) {   // (so is the benchmark's: its ms per frame)
                exitNote = benchNote(paths);
                Log.i("svc", exitNote);
            }
            if ("lobby".equals(mode)) {   // a lobby that dies at once is not started again from the app icon
                // (a lobby the app closed for the GPU driver's fault is no broken lobby: the icon still opens it next time;
                // nor one the player closed (Stop, swiped away: killed, rc not 0) or Android's low-memory killer ended:
                // the Fold7's icon showed the launcher after a lobby closed early, 2026-11-10)
                Prefs.setLobbyFailedFast(this, rc != 0 && rc != 137 && !closing && !driverLost
                        && android.os.SystemClock.elapsedRealtime() - started < 60_000);
                showLauncher = rc != 0;   // quitting the lobby closes the app; a failure shows the launcher and its log
            }
        } catch (InterruptedException e) {
            setStatus("stopped");
        } catch (Exception e) {
            Log.e("svc", "play failed", e);
            setStatus("launch failed: " + e.getMessage());
        } finally {
            virgl.stop();
            xserver.stop();
            engine = null;
            closeDisplay(showLauncher && !closing);
            // nothing left running in any case (the launcher shown or not; the status stays for it): no notification
            // left behind ("Game ended" stayed once onTaskRemoved no longer took the app's own closing for a swipe)
            close();
        }
    }

    /** Closes the X display activity (Termux:X11's ACTION_STOP) and, if asked, brings the launcher back with the result. */
    private void closeDisplay(boolean showLauncher) {
        displayClosedByApp = true;
        sendBroadcast(new Intent(com.termux.x11.MainActivity.ACTION_STOP).setPackage(getPackageName()));
        if (!showLauncher) return;
        try {
            startActivity(new Intent(this, LauncherActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (Exception e) { Log.e("svc", "could not reopen the launcher", e); }
    }

    private void stopEverything() { stopEverything(true); }

    /** say: the status becomes "stopped" (not when this service ends itself after a game: its result stays). */
    private void stopEverything(boolean say) {
        if (installer != null) installer.cancel();
        if (updater != null) updater.cancel();
        Proc e = engine;   // (read once: the worker's finally sets it to null meanwhile; XServer.stop)
        if (e != null) e.kill();
        Proc.killAll();          // container setup steps (proot) started by the installer
        xserver.stop();
        if (worker != null) worker.interrupt();
        if (say) setStatus("stopped");
    }

    /** The notification again for the same status (its title says loading or running: notification). */
    private void refreshNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && !closing) nm.notify(1, notification(status));
    }

    private void setStatus(String s) {
        if (s.equals(status)) return;   // (one Stop passes the action, the game thread and onDestroy: "stopped" three times)
        status = s;
        Log.i("svc", s);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && !closing) nm.notify(1, notification(s));
    }

    private void acquireWakeLock() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bardroid:game");
            wakeLock.acquire();
        }
    }
    private void releaseWakeLock() { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); wakeLock = null; }

    // (named for what it is in Android's notification settings, where "BAR Droid", the project's name, meant nothing to
    // a player of "Beyond All Reason"; made again each start, so an existing channel takes the name: Android keeps the
    // player's own choices for it, its importance and sound)
    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel c = new NotificationChannel(CHANNEL, getString(R.string.channel_game), NotificationManager.IMPORTANCE_LOW);
        c.setDescription(getString(R.string.channel_game_desc));
        nm.createNotificationChannel(c);
    }

    /**
     * GL check's answer in a line (launch-bar.sh writes glxinfo's to $BAR/logs/glcheck-<driver>.txt): the renderer and
     * the OpenGL version, or that there was none.
     */
    static String glCheckNote(Paths paths, long startedElapsed) {
        java.io.File newest = null;
        java.io.File[] files = new java.io.File(paths.bar, "logs").listFiles((d, n) -> n.startsWith("glcheck-") && n.endsWith(".txt"));
        for (java.io.File f : files == null ? new java.io.File[0] : files)
            if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
        long startedWall = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - startedElapsed);
        if (newest == null || newest.lastModified() < startedWall - 5000) return "GL check: no result (see the log)";
        String renderer = null, version = null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(newest))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("OpenGL renderer string:")) renderer = line.substring(23).trim();
                else if (line.startsWith("OpenGL version string:")) version = line.substring(22).trim();
            }
        } catch (java.io.IOException e) { return "GL check: no result (see the log)"; }
        if (renderer == null) return "GL check: no OpenGL from the GPU (see the log)";
        renderer = StatusText.gpuName(renderer);   // ("FD740": Freedreno's name for the Adreno 740)
        if (version == null) return "GL check: " + renderer;
        // ("4.3 (Compatibility Profile) Mesa 27.0.0-devel (git-6f90e92dfd)": the numbers; the rest is in the log)
        java.util.regex.Matcher mesa = java.util.regex.Pattern.compile("Mesa (\\S+)").matcher(version);
        // (each name kept with its number, no-break spaces and hyphens: the launcher broke the line between "Mesa" and
        // "27.0.0-devel", dev phone 2026-11-17)
        return "GL check: " + renderer + ", OpenGL " + version.split(" ")[0]
                + (mesa.find() ? ", Mesa " + mesa.group(1).replace('-', '‑') : "");
    }

    /** The benchmark in a line, from this run's infolog (StatusText.benchNote). */
    static String benchNote(Paths paths) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(new java.io.File(paths.bar, "infolog.txt")))) {
            for (String l; (l = r.readLine()) != null; ) lines.add(l);
        } catch (java.io.IOException ignored) {}
        return StatusText.benchNote(lines);
    }

    /**
     * The engine's fatal error in this run's infolog (StatusText.engineFatal), the last one; null if there is none. A
     * message over several lines ("Errors:" and the content errors under it) is read up to its closing quote.
     */
    static String engineFatal(Paths paths) {
        String found = null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(new java.io.File(paths.bar, "infolog.txt")))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (StatusText.isChat(l)) continue;   // (anyone's words with the engine's fatal line in them: not BAR's message)
                if (l.contains("[ExitSpringProcess] errorMsg=\"")) {
                    StringBuilder all = new StringBuilder(l);
                    for (int n = 0; n < 20 && all.indexOf("\" msgCaption=") < 0; n++) {
                        String next = r.readLine();
                        if (next == null) break;
                        all.append('\n').append(next);
                    }
                    l = all.toString();
                }
                String m = StatusText.engineFatal(l);
                if (m != null) found = m;
            }
        } catch (java.io.IOException ignored) {}
        return found;
    }

    // (the status is the title: Android's header above it names the app; a "BAR Droid" title under "Beyond All Reason"
    // named it twice, two ways)
    private Notification notification(String status) {
        // a tap: back to the game while one runs (as the app icon, StartActivity; it opened the launcher, with the game
        // left in its floating window), else the launcher (installing, updating, a game that ended)
        boolean game = status != null && status.startsWith("running");
        Intent open = game ? new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                : new Intent(this, LauncherActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, game ? 2 : 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, GameService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)   // (the app's marker; it was Android's media "play" triangle)
                // (loading as the launcher says it: the notification said "Skirmish running" over the loading screen,
                // dev phone 2026-11-18; refreshNotification as the loading ends)
                .setContentTitle(StatusText.forPlayers(status, loading, inGame, playingReplay))
                // (while a game runs, what the tap and the button do: the title alone left the line under it empty)
                .setContentText(game ? StatusText.returnLine(status, inGame, playingReplay) : null)
                .setContentIntent(pi)
                .setOngoing(true);
        // (up: how long it has run, counting, where the time it was posted stood; dev phone screenshot 2026-11-19)
        long since = upSince;
        if (game && !loading && since > 0) b.setWhen(since).setUsesChronometer(true).setShowWhen(true);
        // (no clock time otherwise: "Game loading 07:06" and then "Game running 00:20" read as two kinds of time, dev
        // phone screenshots of the shade 2026-11-19)
        else b.setShowWhen(false);
        // (closing: no Stop, one is on its way; closeGently ignores another)
        if (status == null || !status.startsWith("closing")) {
            b.addAction(new Notification.Action.Builder(null, "Stop", stopPi).build());
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        stopEverything(!closing);   // (closing: Stop or a swipe said so already, or a game ended and its result stays)
        super.onDestroy();
    }

    public static void start(Context ctx, String action, String mode) {
        Intent i = new Intent(ctx, GameService.class).setAction(action);
        if (mode != null) i.putExtra(EXTRA_MODE, mode);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
    }
}
