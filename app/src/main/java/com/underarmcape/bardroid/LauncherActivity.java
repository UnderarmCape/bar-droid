package com.underarmcape.bardroid;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;

/**
 * The launcher, as BAR's main menu (Kailil, 2027-01-01: "fully rebuild the launcher menu to look like BAR's main menu ...
 * heavily simplify the options and make a simple and advanced toggle ... first time installer's should boot straight into
 * the sleeky launcher that just installs automoatically the game ... then launches the game"): Play, Play vs AI, and the
 * pages Controls, Guide and Settings in BAR's framed panel. The app icon opens StartActivity (straight into the lobby);
 * this screen is the first start, where BAR downloads by itself and then starts, long-press the icon → "Launcher", or
 * what is left when something failed.
 */
public class LauncherActivity extends AppCompatActivity {
    private TextView titleView, statusView, percentView, deviceView, logView;
    private ScrollView logScroll;
    private Button stopButton, playButton;
    private ProgressBar progressBar;
    private boolean logFollows = true;   // the newest line stays in view, unless the reader has scrolled back
    private final Handler handler = new Handler(Looper.getMainLooper());
    // The log box: the lines that arrive together go in as one append on the main thread (a game's engine writes
    // hundreds a second while it loads), and the box holds LOG_BOX_MAX lines at most, cut back to the last LOG_BOX_KEEP.
    // It was made again from all of Log's 4000 kept lines whenever its laid-out rows passed 2500, which they then
    // still did: every line that followed laid the whole box out again, and with the launcher in front of a running
    // game (its picture-in-picture window) the app stopped answering ("isn't responding", dev phone 2026-11-19 23:39:
    // the main thread 92 s in TextView.setText). Lines are counted, not the box's wrapped rows.
    private static final int LOG_BOX_MAX = 1500, LOG_BOX_KEEP = 1000;
    private final StringBuilder pendingLog = new StringBuilder();
    private boolean pendingSvc, logFlushPosted;
    private int logLines;
    private final Log.Listener logListener = line -> {
        synchronized (pendingLog) {
            pendingLog.append(line).append('\n');
            if (line.contains(" [svc] ")) pendingSvc = true;
            if (logFlushPosted) return;
            logFlushPosted = true;
        }
        handler.post(this::flushLog);
    };
    private final Runnable ticker = new Runnable() { @Override public void run() { refresh(); handler.postDelayed(this, 1500); } };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_launcher);
        titleView = findViewById(R.id.title);
        statusView = findViewById(R.id.status);
        percentView = findViewById(R.id.percent);
        progressBar = findViewById(R.id.progress);
        deviceView = findViewById(R.id.device);
        logView = findViewById(R.id.log);
        logScroll = findViewById(R.id.logScroll);
        stopButton = findViewById(R.id.btnStop);
        playButton = findViewById(R.id.btnLobby);
        // (scrollTo: fullScroll takes the focus with it, out of a field being typed in, at every new line)
        logView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (logFollows) logScroll.scrollTo(0, b); });
        // (the box as tall as its lines, up to the layout's 300 dp: after a start two lines sat over an empty dark box
        // the screen's height tall, dev phone 2026-11-08; the log is last in its column, nothing moves under it)
        final int logMax = logScroll.getLayoutParams().height;
        logView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int want = Math.min(logMax, b - t);
            android.view.ViewGroup.LayoutParams lp = logScroll.getLayoutParams();
            if (want > 0 && lp.height != want) {
                lp.height = want;
                logScroll.post(() -> logScroll.setLayoutParams(lp));
            }
        });

        // Edge to edge: BAR's picture under Android's bars, the menu and the panel clear of them (and of the keyboard)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        View root = findViewById(R.id.root);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (v, in) -> {
            androidx.core.graphics.Insets i = in.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()
                    | androidx.core.view.WindowInsetsCompat.Type.displayCutout() | androidx.core.view.WindowInsetsCompat.Type.ime());
            int edge = dp(10);
            v.setPadding(Math.max(edge, i.left), Math.max(edge, i.top), Math.max(edge, i.right), Math.max(edge, i.bottom));
            return in;
        });

        playButton.setOnClickListener(v -> {
            if (running()) returnToGame(); else start(GameService.ACTION_PLAY, "lobby");
        });
        findViewById(R.id.btnPlay).setOnClickListener(v -> start(GameService.ACTION_PLAY, "skirmish"));
        findViewById(R.id.btnControls).setOnClickListener(v -> show(page == R.id.pageControls ? R.id.pageHome : R.id.pageControls));
        findViewById(R.id.btnGuide).setOnClickListener(v -> show(page == R.id.pageGuide ? R.id.pageHome : R.id.pageGuide));
        findViewById(R.id.btnSettings).setOnClickListener(v -> show(page == R.id.pageSettings ? R.id.pageHome : R.id.pageSettings));
        findViewById(R.id.btnBack).setOnClickListener(v -> show(R.id.pageHome));
        findViewById(R.id.btnToGuide).setOnClickListener(v -> show(R.id.pageGuide));
        getOnBackPressedDispatcher().addCallback(this, back);
        stopButton.setOnClickListener(v -> GameService.start(this, GameService.ACTION_STOP, null));
        // (BAR's own pages on its site: the repository's guide is not public)
        findViewById(R.id.btnBarGuides).setOnClickListener(v -> web("https://www.beyondallreason.info/guides"));
        findViewById(R.id.btnBarKeys).setOnClickListener(v -> web("https://www.beyondallreason.info/commands-2-0-grid"));

        findViewById(R.id.btnInstall).setOnClickListener(v -> start(GameService.ACTION_INSTALL, null));
        findViewById(R.id.btnBench).setOnClickListener(v -> start(GameService.ACTION_PLAY, "bench"));
        findViewById(R.id.btnShareLogs).setOnClickListener(v -> LogShare.share(this));
        findViewById(R.id.btnDisplayPrefs).setOnClickListener(v -> startActivity(new Intent(this, com.termux.x11.LoriePreferences.class)));
        Button glcheck = findViewById(R.id.btnGlCheck);
        glcheck.setOnClickListener(v -> start(GameService.ACTION_PLAY, "glcheck"));
        // Developer hook: long-press keeps the X display (and GPU server) up for an hour without starting the game,
        // so GL programs can be tried inside the container with tools\container-shell.bat. A developer's build only (a
        // player's long press had an hour of a black screen and a wake lock; release overhaul item 11, 2026-11-21).
        if (Prefs.developer(this)) {
            glcheck.setOnLongClickListener(v -> { GameService.start(this, GameService.ACTION_PLAY, "shell"); return true; });
        }
        // With a gamepad or keys (out of touch mode) the focus went to the scroll views: nothing to press. They pass it on
        // to their buttons and settings, Play first.
        for (int id : PAGES) findViewById(id).setFocusable(false);
        playButton.setFocusedByDefault(true);

        // (a pad connected and nothing chosen yet: the games start with it)
        if (!Prefs.inputChosen && ControllerBridge.anyPad()) Prefs.firstInput = InputMode.PAD;
        inputs(R.id.homeInputs);
        inputs(R.id.controlInputs);
        ((CheckBox) findViewById(R.id.cbMouseOnly)).setOnCheckedChangeListener((v, on) -> {
            if (on != Prefs.mouseOnly) choose(on ? InputMode.MOUSE : Prefs.firstInput);
        });
        loadSettingsIntoUi();
        saveAsChanged(findViewById(R.id.pageSettings));
        ((android.widget.RadioGroup) findViewById(R.id.rgLevel)).setOnCheckedChangeListener((g, id) -> {
            Prefs.advancedSettings = id == R.id.rbAdvanced;
            Prefs.save(this);
            level();
        });
        ((android.widget.RadioGroup) findViewById(R.id.rgGuide)).setOnCheckedChangeListener((g, id) -> guide(
                id == R.id.rbGuidePad ? InputMode.PAD : id == R.id.rbGuideMouse ? InputMode.MOUSE : InputMode.TOUCH));
        explainSettings(findViewById(android.R.id.content), secondaryTextColor());
        GameService.noteLowMemoryExit(this);   // (also opened later than that: the long-press shortcut)
        deviceView.setText(deviceSummary());
        show(savedInstanceState != null ? savedInstanceState.getInt("page", R.id.pageHome) : R.id.pageHome);
        // (not when Android restores the screen, as it does after ending the app for lack of memory: it hands back the
        // first intent, and the game or benchmark started all over again by itself; removeExtra does not outlive that)
        if (savedInstanceState == null) startFromIntent(getIntent());

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); startFromIntent(intent); }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        // (BAR's picture cut for the screen's shape: drawable-port)
        ((android.widget.ImageView) findViewById(R.id.background)).setImageResource(R.drawable.launcher_bg);
        fitLayout();
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---- pages -------------------------------------------------------------------------------------

    private static final int[] PAGES = { R.id.pageHome, R.id.pageControls, R.id.pageGuide, R.id.pageSettings };
    private int page = R.id.pageHome;
    /** Android's Back and the page's arrow: back to the menu. */
    private final androidx.activity.OnBackPressedCallback back = new androidx.activity.OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { show(R.id.pageHome); }
    };

    private void show(int id) {
        if (page == R.id.pageSettings && id != page) saveSettings();   // (a field typed in)
        boolean turned = id != page;
        page = id;
        for (int p : PAGES) findViewById(p).setVisibility(p == id ? View.VISIBLE : View.GONE);
        if (turned) ((ScrollView) findViewById(id)).scrollTo(0, 0);
        boolean home = id == R.id.pageHome;
        back.setEnabled(!home);
        findViewById(R.id.btnControls).setSelected(id == R.id.pageControls);
        findViewById(R.id.btnGuide).setSelected(id == R.id.pageGuide);
        findViewById(R.id.btnSettings).setSelected(id == R.id.pageSettings);
        findViewById(R.id.pageHead).setVisibility(home ? View.GONE : View.VISIBLE);
        ((TextView) findViewById(R.id.pageTitle)).setText(id == R.id.pageControls ? R.string.page_controls
                : id == R.id.pageGuide ? R.string.page_guide : R.string.page_settings);
        findViewById(R.id.rgLevel).setVisibility(id == R.id.pageSettings ? View.VISIBLE : View.GONE);
        findViewById(R.id.rgGuide).setVisibility(id == R.id.pageGuide ? View.VISIBLE : View.GONE);
        if (id == R.id.pageGuide && turned) {   // (the player's own way first)
            android.widget.RadioGroup g = findViewById(R.id.rgGuide);
            int own = chosen().equals(InputMode.PAD) ? R.id.rbGuidePad : chosen().equals(InputMode.MOUSE) ? R.id.rbGuideMouse : R.id.rbGuideTouch;
            if (g.getCheckedRadioButtonId() != own) g.check(own); else guide(chosen());
        }
        if (id == R.id.pageSettings) level();
        fitLayout();
    }

    private void guide(String input) {
        LauncherGuide.fill(findViewById(R.id.guideList), input);
        ((ScrollView) findViewById(R.id.pageGuide)).scrollTo(0, 0);
        findViewById(R.id.btnBarKeys).setVisibility(InputMode.MOUSE.equals(input) ? View.VISIBLE : View.GONE);
    }

    private void web(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException e) { Toast.makeText(this, url, Toast.LENGTH_LONG).show(); }
    }

    /** Settings, as BAR's: Simple shows what most players change, Advanced everything. */
    private void level() {
        ((android.widget.RadioGroup) findViewById(R.id.rgLevel)).check(Prefs.advancedSettings ? R.id.rbAdvanced : R.id.rbSimple);
        for (int id : new int[]{R.id.advGame, R.id.advControls, R.id.advGraphics, R.id.advAll})
            findViewById(id).setVisibility(Prefs.advancedSettings ? View.VISIBLE : View.GONE);
    }

    /**
     * Wide (600 dp or more: sideways, unfolded): the menu at the left, the panel beside it. Upright: the logo, the panel,
     * the menu under it; a page opened takes the whole screen. The menu's second to fifth button two to a row where the
     * screen is short.
     */
    private void fitLayout() {
        android.content.res.Configuration cfg = getResources().getConfiguration();
        boolean wide = cfg.screenWidthDp >= 600, home = page == R.id.pageHome;
        int h = cfg.screenHeightDp;
        LinearLayout root = findViewById(R.id.root), column = findViewById(R.id.column), panel = findViewById(R.id.panel);
        LinearLayout to = wide ? root : column;
        if (panel.getParent() != to) {
            ((ViewGroup) panel.getParent()).removeView(panel);
            to.addView(panel, 1);
        }
        int fill = LinearLayout.LayoutParams.MATCH_PARENT, wrap = LinearLayout.LayoutParams.WRAP_CONTENT;
        float columnDp = Math.max(230, Math.min(340, cfg.screenWidthDp * 0.34f));
        column.setLayoutParams(new LinearLayout.LayoutParams(wide ? dp(columnDp) : fill, fill));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(wide ? 0 : fill, wide ? fill : 0, 1);
        p.leftMargin = wide ? dp(14) : 0;
        p.topMargin = p.bottomMargin = wide || !home ? 0 : dp(10);
        panel.setLayoutParams(p);

        boolean pairs = wide ? h < 340 : h < 680;
        int buttons = pairs ? 3 : 5;
        float logo = wide ? Math.min(columnDp * 0.4f, h * 0.2f) : Math.min(150, h * 0.17f);
        // (wide: the buttons share the height under the logo; upright they leave the panel half the screen)
        float room = wide ? h - 30 - logo - 12 : h * 0.42f;
        float button = Math.max(38, Math.min(54, room / (buttons + 0.3f) - 6));
        View logoView = findViewById(R.id.logo), menu = findViewById(R.id.menu);
        // (a small window, split screen: the panel needs the room more than the logo)
        logoView.setVisibility(wide || home && h >= 560 ? View.VISIBLE : View.GONE);
        menu.setVisibility(wide || home ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(fill, dp(logo));
        l.bottomMargin = wide ? dp(12) : 0;
        logoView.setLayoutParams(l);
        LinearLayout.LayoutParams play = new LinearLayout.LayoutParams(fill, dp(button * 1.25f));
        play.bottomMargin = dp(6);
        playButton.setLayoutParams(play);
        for (int id : new int[]{R.id.menuRow1, R.id.menuRow2}) {
            LinearLayout row = findViewById(id);
            row.setOrientation(pairs ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            for (int i = 0; i < row.getChildCount(); i++) {
                LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(pairs ? 0 : fill, dp(button), pairs ? 1 : 0);
                b.bottomMargin = id == R.id.menuRow2 && (pairs || i == 1) ? 0 : dp(6);
                b.leftMargin = pairs && i == 1 ? dp(6) : 0;
                row.getChildAt(i).setLayoutParams(b);
            }
        }
        menu.setLayoutParams(new LinearLayout.LayoutParams(fill, wrap));
    }

    // ---- how to play -------------------------------------------------------------------------------

    /** What the player plays with: the gamepad's start, or the mouse and keyboard alone, or touch. */
    private static String chosen() { return Prefs.mouseOnly ? InputMode.MOUSE : Prefs.firstInput; }

    private void choose(String input) {
        Prefs.mouseOnly = InputMode.MOUSE.equals(input);
        if (!Prefs.mouseOnly) Prefs.firstInput = input;
        Prefs.inputChosen = true;
        Prefs.save(this);
        Log.i("app", "controls: " + input + (Prefs.mouseOnly ? " only" : "") + " (launcher)");
        showInputs();
    }

    private void inputs(int cards) {
        View v = findViewById(cards);
        v.findViewById(R.id.inputTouch).setOnClickListener(b -> choose(InputMode.TOUCH));
        v.findViewById(R.id.inputPad).setOnClickListener(b -> choose(InputMode.PAD));
        v.findViewById(R.id.inputMouse).setOnClickListener(b -> choose(InputMode.MOUSE));
    }

    private void showInputs() {
        String in = chosen();
        for (int cards : new int[]{R.id.homeInputs, R.id.controlInputs}) {
            View v = findViewById(cards);
            v.findViewById(R.id.inputTouch).setSelected(InputMode.TOUCH.equals(in));
            v.findViewById(R.id.inputPad).setSelected(InputMode.PAD.equals(in));
            v.findViewById(R.id.inputMouse).setSelected(InputMode.MOUSE.equals(in));
        }
        int note = InputMode.PAD.equals(in) ? (ControllerBridge.anyPad() ? R.string.input_pad_note : R.string.input_pad_none)
                : InputMode.MOUSE.equals(in) ? (ControllerBridge.anyMouse(true) ? R.string.input_mouse_note : R.string.input_mouse_none)
                : R.string.input_touch_note;
        ((TextView) findViewById(R.id.homeInputNote)).setText(note);
        ((TextView) findViewById(R.id.controlInputNote)).setText(note);
        ((CheckBox) findViewById(R.id.cbMouseOnly)).setChecked(Prefs.mouseOnly);
    }

    // ---- the first start ---------------------------------------------------------------------------

    private static final long NEED_BYTES = 6L << 30;
    /** BAR not installed: it downloads by itself as the launcher opens, once per process (after a Stop the button does). */
    private static boolean autoDone;
    private final InstallProgress progress = new InstallProgress();

    /** There on a phone with a Qualcomm Adreno GPU (the pictures' test puts its own here). */
    static File gpu = new File("/dev/kgsl-3d0");

    /** Why the first download does not start by itself, in the player's words; null: it does. */
    private String whyWait(Installer inst) {
        if (!Prefs.EMULATOR_BUILD && !gpu.exists()) return getString(R.string.home_wait_gpu);
        long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
        // (one cut short has its share on the phone already, and says itself when the room runs out: Installer)
        if (free < NEED_BYTES && !inst.isDone("rootfs")) return getString(R.string.home_wait_space, gb(free));
        android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
        if (cm == null) return null;
        if (cm.getActiveNetwork() == null) return getString(R.string.home_wait_net);
        return cm.isActiveNetworkMetered() ? getString(R.string.home_wait_metered) : null;
    }

    /** The launcher is in front: a first install that ends starts BAR (GameService.play), else it says it is ready. */
    static volatile boolean shown;

    /** A start takes what the screen shows: a setting changed and left unsaved was ignored without a word. */
    private static final int[] START_BUTTONS = { R.id.btnInstall, R.id.btnPlay, R.id.btnGlCheck, R.id.btnBench };

    private static boolean running() { return GameService.busy() && GameService.status().startsWith("running"); }

    private void returnToGame() {
        startActivity(new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void start(String action, String mode) {
        saveSettings();
        if (GameService.busy()) {   // (the service ignores it: said, not a tap that did nothing)
            Toast.makeText(this, InstallProgress.installing(GameService.status()) ? R.string.toast_installing : R.string.toast_running,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        autoDone = true;
        show(R.id.pageHome);   // (where what it does is said)
        GameService.start(this, action, mode);
    }

    /**
     * Leaving the launcher keeps what it shows too (Kailil's Fold7, 2026-11-09: "Play upright" ticked, the launcher left
     * by Home and the lobby opened from the app icon: the box was never saved and the lobby stayed sideways).
     */
    @Override
    protected void onPause() {
        saveSettings();
        // (and a text field left focused, the map's above all, let go: back in the launcher after a game its list of maps
        // and Android's keyboard came up over the settings at once; dev phone 2026-11-19. The activity's root layout takes
        // the focus, before its children, so none of the fields gets it on the way back: the settings' scroll view handed
        // it on to its first field, the map's, whose focus opens the list)
        View focused = getCurrentFocus();
        android.view.ViewGroup content = findViewById(android.R.id.content);
        View root = content != null && content.getChildCount() > 0 ? content.getChildAt(0) : null;
        if (focused instanceof EditText && root instanceof android.view.ViewGroup) {
            if (focused instanceof android.widget.AutoCompleteTextView)
                ((android.widget.AutoCompleteTextView) focused).dismissDropDown();
            android.view.inputmethod.InputMethodManager imm = getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
            ((android.view.ViewGroup) root).setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            root.setFocusableInTouchMode(true);
            root.requestFocus();
        }
        super.onPause();
    }

    /**
     * "start bench" in the intent starts BAR's benchmark scenario unattended (tools/phone-bench.ps1:
     * adb shell am start -n com.underarmcape.bardroid/.LauncherActivity --es start bench); "start skirmish" the
     * Play vs AI game (tools/phone-memory.ps1).
     */
    private void startFromIntent(Intent intent) {
        String start = intent == null ? null : intent.getStringExtra("start");
        // ("start crashtest", a developer's build only: an exception no code catches, so that its stack in
        // launcher.log can be checked, ExitRecord; RC 0.2.0 item 6)
        if ("crashtest".equals(start) && Prefs.developer(this)) {
            intent.removeExtra("start");
            Log.i("app", "crash test asked for: an exception thrown on purpose");
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                throw new IllegalStateException("BAR Droid crash test (start crashtest): thrown on purpose");
            });
            return;
        }
        if (!"bench".equals(start) && !"skirmish".equals(start)) return;
        // (a developer's build only: the launcher is exported, and any app on the phone could start a game or the
        // benchmark this way; 2026-11-21)
        if (!Prefs.developer(this)) return;
        intent.removeExtra("start");   // (not again when the screen is recreated)
        autoDone = true;   // (its own start installs first where BAR is not: no second one beside it)
        GameService.start(this, GameService.ACTION_PLAY, start);
    }

    @Override protected void onStart() {
        super.onStart();
        shown = true;
        // (BAR's first install ended while the player was elsewhere: they are back, so it starts)
        String ready = GameService.takeReady();
        if (ready != null) start(GameService.ACTION_PLAY, ready);
        showInputs();   // (a mouse or pad connected meanwhile, or the switch in BAR's settings)
        // (the box from Log's last lines each time the launcher is shown: while it was hidden it heard none)
        setLog(Log.tail(LOG_BOX_KEEP));
        Log.addListener(logListener);
        handler.post(ticker);
        mapCapLabel();   // (the maps' size now: a game since may have downloaded some, its start removed others)
        // (and the device lines: a phone build set aside by the game since, or a BAR update, changed the engine line;
        // it said "(phone build)" until the launcher was made again; review 2026-11-16)
        deviceView.setText(deviceSummary());
        refreshMapList();
    }

    private MapAdapter mapsAdapter;
    private long mapsStamp;

    /**
     * Play vs AI's drop-down of maps: all of them while the field holds one of their names exactly (a tap on the field:
     * the keyboard coming up re-filtered the list by the field's own text, and it showed that one map, dev phone
     * 2026-11-19), else those whose name has the typed text anywhere in it.
     */
    static final class MapAdapter extends android.widget.ArrayAdapter<String> {
        private final java.util.List<String> source = new java.util.ArrayList<>();

        MapAdapter(android.content.Context c, java.util.List<String> maps) {
            super(c, android.R.layout.simple_dropdown_item_1line, new java.util.ArrayList<>(maps));
            source.addAll(maps);
        }

        void setMaps(java.util.List<String> maps) {
            synchronized (source) { source.clear(); source.addAll(maps); }
            setNotifyOnChange(false);
            clear();
            addAll(maps);
            notifyDataSetChanged();
        }

        private final android.widget.Filter filter = new android.widget.Filter() {
            @Override protected FilterResults performFiltering(CharSequence c) {
                String q = c == null ? "" : c.toString().trim().toLowerCase(java.util.Locale.ROOT);
                java.util.List<String> maps;
                synchronized (source) { maps = new java.util.ArrayList<>(source); }
                boolean exact = false;
                for (String m : maps) if (m.toLowerCase(java.util.Locale.ROOT).equals(q)) { exact = true; break; }
                java.util.List<String> out = new java.util.ArrayList<>();
                for (String m : maps) if (q.isEmpty() || exact || m.toLowerCase(java.util.Locale.ROOT).contains(q)) out.add(m);
                FilterResults r = new FilterResults();
                r.values = out;
                r.count = out.size();
                return r;
            }

            @SuppressWarnings("unchecked")
            @Override protected void publishResults(CharSequence c, FilterResults r) {
                setNotifyOnChange(false);
                clear();
                if (r.values != null) addAll((java.util.List<String>) r.values);
                notifyDataSetChanged();
            }
        };

        @Override public android.widget.Filter getFilter() { return filter; }
    }

    /** The newest engine archive cache's time (0: none): it changes when an engine run scanned the maps again. */
    static long archiveCacheStamp(File bar) {
        File[] caches = new File(bar, "cache").listFiles((d, n) -> n.startsWith("ArchiveCache") && n.endsWith(".lua"));
        long newest = 0;
        for (File f : caches == null ? new File[0] : caches) newest = Math.max(newest, f.lastModified());
        return newest;
    }

    /**
     * Play vs AI's map list made again when the engine's archive cache changed: it was made once, when the launcher was
     * created, and kept the maps of then after a game downloaded others or the map storage limit removed some. The
     * cache is ~4.6 MB, read only when it changed (dev phone, 2026-11-12).
     */
    private void refreshMapList() {
        File bar = new Paths(this).bar;
        long stamp = archiveCacheStamp(bar);
        if (mapsAdapter == null || stamp == mapsStamp) return;
        mapsStamp = stamp;
        loadMapsInBackground(mapsAdapter, bar);
    }

    /**
     * The map list read from the archive cache off the main thread: 4.4 MB read and parsed (~40 ms on the laptop, a
     * phone's first run several times that) each time the launcher came back after a game that rewrote the cache, and
     * at its start; the list follows when it is read (review 2026-11-20).
     */
    private void loadMapsInBackground(MapAdapter adapter, File bar) {
        new Thread(() -> {
            long t0 = android.os.SystemClock.elapsedRealtime();
            java.util.List<String> now = installedMaps(bar);
            long ms = android.os.SystemClock.elapsedRealtime() - t0;
            handler.post(() -> {
                adapter.setMaps(now);
                Log.i("app", "map list made again: " + now.size() + " maps (" + ms + " ms, off the main thread)");   // (tools)
            });
        }, "map list").start();
    }
    @Override protected void onStop() { shown = false; Log.removeListener(logListener); handler.removeCallbacks(ticker); super.onStop(); }

    private void refresh() {
        Installer inst = new Installer(this, BarApp.get().paths());
        boolean installed = inst.isInstalled();
        if (!installed && !autoDone && !GameService.busy() && whyWait(inst) == null) {
            Log.i("app", "BAR is not installed: it downloads by itself and starts");
            start(GameService.ACTION_PLAY, "lobby");
        }
        String s = GameService.status();
        boolean busy = GameService.busy();
        // (BAR's update check at a first install's end is its last stretch; at every other start it is a start)
        boolean installing = busy && InstallProgress.installing(s) && (!s.startsWith("update:") || progress.tenths() > 0);
        if (installing) progress.update(s, android.os.SystemClock.elapsedRealtime());
        findViewById(R.id.progressRow).setVisibility(installing ? View.VISIBLE : View.GONE);
        progressBar.setProgress(progress.tenths());
        percentView.setText(progress.percent());

        // (one button for the next step, whatever it is)
        boolean offer = !installed && !busy, failed = offer && s.startsWith("install failed: ");
        playButton.setText(running() ? R.string.btn_return : failed ? R.string.btn_try_again : offer ? R.string.btn_download : R.string.btn_lobby);
        // (the buttons that start something dim while a game runs: the service takes no start then, and they looked
        // ready, dev phone 2026-11-16; a tap says so, start)
        for (int id : START_BUTTONS) findViewById(id).setAlpha(busy ? 0.5f : 1f);
        playButton.setAlpha(busy && !running() ? 0.5f : 1f);
        // (after a crash here "idle" can hide a game's processes, which Stop still ends; while a Stop is already closing
        // the game the service takes no second one, GameService.closeGently)
        boolean stale = !busy && !installing && inGameLeft();
        stopButton.setVisibility(busy || stale ? View.VISIBLE : View.GONE);
        stopButton.setAlpha(s.startsWith("closing") ? 0.5f : 1f);

        // (again on each refresh in the process's first 20 s: Android restarts the app within a second of ending it and
        // files the reason a moment later, so the launcher it restores asked too early; an IPC, not for every tick)
        if (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime() < 20_000)
            GameService.noteLowMemoryExit(this);
        if (installing) {
            titleView.setText(R.string.home_installing);
            setIfNew(statusView, progress.words() + "\n" + getString(R.string.home_install_note));
            return;
        }
        if (offer) {
            String why = failed ? s.substring(16) : whyWait(inst);
            titleView.setText(failed ? R.string.home_stopped : R.string.home_download);
            android.text.SpannableString t = new android.text.SpannableString(why != null
                    ? Character.toUpperCase(why.charAt(0)) + why.substring(1) : getString(R.string.home_install_note));
            if (why != null) warn(t, 0, t.length());
            statusView.setText(t);
            return;
        }
        String note = GameService.exitNote();
        // (a failure says so and where to look, not "Installed, game ended with an error (3)"; with a note under it, the
        // engine's own message, that note says why)
        titleView.setText(!busy && s.startsWith("game ended with an error")
                ? StatusText.forPlayers(s) + (note != null ? "" : ": the log under Settings, Advanced says why")
                // (what the service does, in the notification's words: "Installed, running (skirmish)" said the install
                // state with the service's own word for it)
                : busy || !(s.equals("idle") || s.equals("stopped") || s.equals("game ended") || s.equals("installed"))
                        ? StatusText.forPlayers(s, GameService.loading(), GameService.inGame(), GameService.playingReplay())
                        : getString(R.string.home_ready));
        String summary = Updater.summary(BarApp.get().paths());
        String head = note != null ? note + "\n" : "";
        android.text.SpannableString text = new android.text.SpannableString(head + summary);
        // (the two warnings in amber: among the facts they read as one more status line, dev phone 2026-11-04; a GL
        // check's or the benchmark's answer is a result, amber only when it failed: "GL check: FD740, OpenGL 4.3" in
        // amber read as a problem, 2026-11-05)
        if (note != null) {
            // (a note's first line is the warning; lines after it, what to do, as a setting's explanation: smaller, grey)
            int nl = note.indexOf('\n'), first = nl < 0 ? note.length() : nl;
            if (!StatusText.isResultNote(note)) warn(text, 0, first);
            else text.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFFFFF), 0, first, 0);
            if (nl >= 0) text.setSpan(new android.text.style.RelativeSizeSpan(0.88f), nl + 1, note.length(), 0);
        }
        int miss = text.toString().indexOf(Updater.MISSES);
        if (miss >= 0) {
            int end = miss + Updater.MISSES.length();
            warn(text, text.toString().lastIndexOf('\n', miss) + 1, end);
            // (the miss it names, under it smaller: in amber at full size, two lines of an engine key's name read as a
            // second, louder warning, dev phone 2026-11-11)
            int detail = text.toString().indexOf('\n', end + 1);
            if (detail < 0) detail = text.length();
            if (end + 1 < detail) text.setSpan(new android.text.style.RelativeSizeSpan(0.88f), end + 1, detail, 0);
        }
        statusView.setText(text);
    }

    /** An engine of an earlier process of the app still there (after a crash): Stop ends it. */
    private boolean inGameLeft() { return !Proc.enginePids().isEmpty(); }

    /** (a screen reader's focus and a selection keep their place while the words stay the same) */
    private static void setIfNew(TextView v, String s) { if (!s.contentEquals(v.getText())) v.setText(s); }

    private static String gb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0);
    }

    private static void warn(android.text.SpannableString text, int start, int end) {
        text.setSpan(new android.text.style.ForegroundColorSpan(0xFFF2B84B), start, end, 0);
    }

    /** A setting's name, and under it what it does, smaller and in the secondary colour: the text after its first line
     *  break (strings.xml). At one size and colour the settings read as one wall of text (dev phone, 2026-11-04). */
    private static void explainSettings(View v, int color) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) explainSettings(g.getChildAt(i), color);
            return;
        }
        // (the settings' boxes, and the text fields' names: style LauncherFieldLabel tags them)
        if (!(v instanceof android.widget.CompoundButton) && !(v instanceof TextView && "explain".equals(v.getTag()))) return;
        TextView t = (TextView) v;
        CharSequence s = t.getText();
        int nl = android.text.TextUtils.indexOf(s, '\n');
        if (nl < 0 || nl + 1 >= s.length()) return;
        android.text.SpannableString text = new android.text.SpannableString(s);
        text.setSpan(new android.text.style.RelativeSizeSpan(0.82f), nl + 1, s.length(), 0);
        text.setSpan(new android.text.style.ForegroundColorSpan(color), nl + 1, s.length(), 0);
        t.setText(text);
    }

    private int secondaryTextColor() { return getColor(R.color.launcher_dim); }

    /** The log's lines, each one's wrapped rest under its words past the time ("03:58:18 "): it started at the box's
     *  edge under the times, read as a line of its own ("(force stopped)", dev phone screenshot 2026-11-18). One
     *  paragraph span over the whole text, its end inclusive, so the lines appended later have it too. */
    private void setLog(CharSequence text) {
        android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder(text);
        int indent = Math.round(logView.getPaint().measureText("00:00:00 "));
        s.setSpan(new android.text.style.LeadingMarginSpan.Standard(0, indent), 0, s.length(),
                android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        logView.setText(s, TextView.BufferType.EDITABLE);
        logLines = lineCount(text);
    }

    private static int lineCount(CharSequence text) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') n++;
        return n;
    }

    private void flushLog() {
        String text;
        boolean svc;
        synchronized (pendingLog) {
            text = pendingLog.toString();
            pendingLog.setLength(0);
            svc = pendingSvc;
            pendingSvc = false;
            logFlushPosted = false;
        }
        if (text.isEmpty()) return;
        logFollows = logScroll.getScrollY() + logScroll.getHeight() >= logView.getHeight();
        int n = lineCount(text);
        if (logLines + n > LOG_BOX_MAX) setLog(Log.tail(LOG_BOX_KEEP));   // (these lines are in Log's already)
        else {
            logView.append(text);
            logLines += n;
        }
        // (the service's own lines are its status: the status line follows at once, not at the next 1.5 s tick; it
        // still read "Ready" after Install / Update had begun)
        if (svc) refresh();
    }

    /**
     * An 8 GB phone (it reports ~7.2 GB; a 12 GB phone ~11 GB): launch-bar.sh starts the game in its low-memory mode
     * there (MemTotal under the same 9.5 GB), without which Android ended every game while it loaded (a Galaxy S23
     * Ultra, 2026-10-29).
     */
    static boolean lowRam(android.content.Context c) {
        android.app.ActivityManager am = c.getSystemService(android.app.ActivityManager.class);
        if (am == null) return false;
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem < 9_500_000_000L;
    }

    /** "Samsung SM-S918U": Android's lowercase maker capitalised; a model that starts with the maker ("Xiaomi 14") alone. */
    static String phoneName(String maker, String model) {
        maker = maker == null ? "" : maker.trim();
        model = model == null ? "" : model.trim();
        if (maker.isEmpty() || model.toLowerCase(java.util.Locale.ROOT).startsWith(maker.toLowerCase(java.util.Locale.ROOT)))
            return model.isEmpty() ? maker : model;
        String m = maker.equals(maker.toLowerCase(java.util.Locale.ROOT))
                ? Character.toUpperCase(maker.charAt(0)) + maker.substring(1) : maker;   // (OnePlus, HMD keep theirs)
        return model.isEmpty() ? m : m + " " + model;
    }

    /** "Adreno 740" from the kernel's gpu_model (StatusText.adrenoModel), or "Adreno" where it cannot be read. */
    private static String adrenoName() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/sys/class/kgsl/kgsl-3d0/gpu_model"))) {
            String m = StatusText.adrenoModel(r.readLine());
            return m != null ? m : "Adreno";
        } catch (java.io.IOException | RuntimeException e) {
            return "Adreno";
        }
    }

    private CharSequence deviceSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(phoneName(Build.MANUFACTURER, Build.MODEL)).append(", Android ").append(Build.VERSION.RELEASE)
          .append(", SoC ").append(Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : Build.HARDWARE).append('\n');
        boolean adreno = gpu.exists();
        // (the GPU driver by its name, not the setting's word: "kgsl" alone meant nothing to a player; both are Mesa's,
        // which the Mesa setting names. On the GPU's line: at the end of the version line it wrapped, "Freedreno" alone
        // on a line under "GPU driver", dev phone 2026-11-15)
        String driver = "kgsl".equals(Prefs.mesaDriver) ? "driver Freedreno"
                : "zink".equals(Prefs.mesaDriver) ? "driver Turnip + Zink"
                : "llvmpipe".equals(Prefs.mesaDriver) ? "drawn on the CPU (llvmpipe)" : Prefs.mesaDriver;
        if (Prefs.EMULATOR_BUILD)
            sb.append("Emulator build (x86_64): OpenGL ")
              .append("virpipe".equals(Prefs.mesaDriver) ? "on the GPU through Android's GLES (virgl)" : "on the CPU (llvmpipe), slow")
              .append("; ").append(Runtime.getRuntime().availableProcessors()).append(" CPU cores\n");
        else
            sb.append(adreno ? "GPU: Qualcomm " + adrenoName() + ", supported; " + driver + "\n"
                             : "GPU: not a Qualcomm Adreno: BAR's graphics will not work on this phone\n");
        StatFs st = new StatFs(getFilesDir().getAbsolutePath());
        // (one decimal: "75.85 GB" and "6.91 GB" said more than a player reads there; downloads keep two, Downloader.human)
        // (what BAR needs only until it is installed: after that "(need ~6 GB)" beside 75 GB free read as a warning, dev
        // phone 2026-11-17; once installed a note only when updates and new maps may not fit)
        long free = st.getAvailableBytes();
        sb.append("Free storage: ").append(gb(free))
          .append(!new Installer(this, BarApp.get().paths()).isInstalled() ? " (need ~6 GB)"
                  : free < 2L << 30 ? " (low: BAR's updates and new maps need room)" : "").append('\n');
        android.app.ActivityManager am = getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        if (am != null) {
            am.getMemoryInfo(mi);
            sb.append("RAM: ").append(gb(mi.totalMem));
            // (the mode's name on the RAM line, what it does under it a step smaller: run on after an em dash, the
            // sentence wrapped over three lines and read as one more fact, dev phone 2026-11-08)
            // (the smaller map only while it is the app's choice, Prefs.mapName: a map the player picked is theirs)
            // (a capital first, as each setting's explanation beside it: in lower case it read as a cut-off line)
            if (lowRam(this)) sb.append(", low-memory mode\n").append(NOTE_START)
                    .append("Plainer unit shading and map detail")
                    .append(!Prefs.mapChosen && Installer.BENCH_MAP.equals(Prefs.mapName) ? ", skirmish on a smaller map" : "")
                    .append("; close other apps before a game")
                    .append(NOTE_END).append('\n');
            else sb.append('\n').append(NOTE_START).append("A match uses about 5-6 GB, part of it in swap").append(NOTE_END).append('\n');
        }
        sb.append("BAR Droid ").append(BuildConfig.VERSION_NAME).append(", engine ").append(Prefs.engineVersion);
        String branch = engineBranchBuild();
        if (branch != null) sb.append(" (BAR Droid build ").append(branch).append(')');
        else if (Prefs.phoneEngine) {   // (Installer.installPhoneEngine; launch-bar.sh starts it, or BAR's official one
            // after the build could not run: its name in .bardroid-phone-failed)
            File bar = new Paths(this).bar, phone = new File(bar, "engine/recoil_" + Prefs.engineVersion + "-phone");
            if (new File(phone, "spring").isFile()) {
                String build = firstLine(new File(phone, "BUILD.txt"));
                sb.append(build != null && build.equals(firstLine(new File(bar, ".bardroid-phone-failed")))
                        ? " (official: the phone build could not run here)" : " (phone build)");
            } else {
                // (BAR moved to an engine this APK has no phone build of, ENGINE-DEFAULT stage 4: the official one runs
                // until an app update brings one; the line said only "engine 2026.09.03" on the Fold7, 2026-11-17)
                sb.append(" (official: the phone build waits for an app update)");
            }
        } else {
            sb.append(" (official)");   // (the launcher's Phone engine off)
        }
        return styleSummary(sb.toString());
    }

    private static final char NOTE_START = '\u0002', NOTE_END = '\u0003';

    /** The phone's name in the primary colour, as the block's title; a note (between NOTE_START and NOTE_END) a step
     *  smaller. In one colour and size the block read as a wall of facts (dev phone, 2026-11-08). */
    private CharSequence styleSummary(String s) {
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        int at = 0;
        java.util.List<int[]> notes = new java.util.ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == NOTE_START) at = b.length();
            else if (c == NOTE_END) notes.add(new int[]{at, b.length()});
            else b.append(c);
        }
        int nl = android.text.TextUtils.indexOf(b, '\n');
        if (nl > 0) {
            b.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.launcher_white)), 0, nl, 0);
            b.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, nl, 0);
        }
        for (int[] n : notes) b.setSpan(new android.text.style.RelativeSizeSpan(0.88f), n[0], n[1], 0);
        return b;
    }

    /**
     * The engine branch's build the games start with instead of BAR's own (docs/ENGINE-SIM.md on engine/sim): its
     * files/bar/dev-env.sh names it (ENGINE="$BAR/engine-sim/gcc-fold"), else null. The launcher said BAR's version
     * while the Fold7 ran the 30 fps build (2026-11-05).
     */
    /** A small text file's first line, trimmed; null when there is none. */
    private static String firstLine(File f) {
        if (!f.isFile()) return null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String l = r.readLine();
            return l == null ? null : l.trim();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private String engineBranchBuild() {
        // (launch-bar.sh runs dev-env.sh in a developer's build only: a release build named an engine it does not start)
        if (!Prefs.developer(this)) return null;
        java.io.File f = new java.io.File(new Paths(this).bar, "dev-env.sh");
        if (!f.isFile()) return null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            for (String line; (line = r.readLine()) != null; ) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("^ENGINE=\"\\$BAR/engine-sim/([^\"/]+)\"").matcher(line.trim());
                if (m.find()) return m.group(1);
            }
        } catch (java.io.IOException e) {
            return null;
        }
        return null;
    }

    /**
     * The maps installed, by the names BAR lists them under ("Starwatcher 1.0"): the engine's archive cache
     * (cache/ArchiveCache*.lua, each archive's archivedata; a map's modtype is 3), sorted. Empty before a first game.
     */
    static java.util.List<String> installedMaps(File bar) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        File[] caches = new File(bar, "cache").listFiles((d, n) -> n.startsWith("ArchiveCache") && n.endsWith(".lua"));
        if (caches == null || caches.length == 0) return new java.util.ArrayList<>(out);
        java.util.Arrays.sort(caches, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));   // (the newest)
        String text;
        try {
            text = new String(java.nio.file.Files.readAllBytes(caches[0].toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException | OutOfMemoryError e) {
            return new java.util.ArrayList<>(out);
        }
        // (each archive's data, to the next one's: its own fields one tab deeper than "archivedata", nested tables such
        // as a dependency list deeper still)
        String[] parts = text.split("archivedata = \\{");
        java.util.regex.Pattern lead = java.util.regex.Pattern.compile("(\\t+)archivedata = \\{");
        for (int i = 1; i < parts.length; i++) {
            java.util.regex.Matcher t = lead.matcher(parts[i - 1].substring(Math.max(0, parts[i - 1].lastIndexOf('\n'))) + "archivedata = {");
            String tabs = (t.find() ? t.group(1) : "\t\t\t") + "\t";
            java.util.regex.Matcher type = java.util.regex.Pattern.compile("\\n" + tabs + "modtype = (\\d+),").matcher(parts[i]);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\n" + tabs + "name = \"([^\"]+)\",").matcher(parts[i]);
            if (type.find() && "3".equals(type.group(1)) && m.find()) out.add(m.group(1));
        }
        return new java.util.ArrayList<>(out);
    }

    /** Map storage's label with what the maps take now (MapStore). */
    private void mapCapLabel() {
        long[] u = MapStore.usage(new Paths(this).bar);
        String size = u[0] >= (1L << 30) ? String.format(java.util.Locale.ROOT, "%.1f GB", u[0] / (double) (1L << 30))
                : (u[0] >> 20) + " MB";
        TextView label = findViewById(R.id.lblMapCap);
        label.setText(getString(R.string.lbl_map_cap_now, getString(R.string.lbl_map_cap), size, (int) u[1]));
        explainSettings(label, secondaryTextColor());   // (its name above, what it does smaller: as the other settings)
    }

    private void loadSettingsIntoUi() {
        ((EditText) findViewById(R.id.edWorkers)).setText(String.valueOf(Prefs.workerThreads));
        android.widget.AutoCompleteTextView mapField = findViewById(R.id.edMap);
        mapField.setText(Prefs.mapName);
        // (a tap drops down every map installed, typing narrows them; any other name still goes, and is downloaded)
        mapsStamp = archiveCacheStamp(new Paths(this).bar);
        MapAdapter maps = new MapAdapter(this, new java.util.ArrayList<>());
        loadMapsInBackground(maps, new Paths(this).bar);
        mapsAdapter = maps;   // (made again in onStart when the engine's archive cache changes: refreshMapList)
        mapField.setAdapter(maps);
        // (a few rows to scroll, a third of the screen at most: with the keyboard up the list stood over the field itself,
        // the name being typed hidden under it, dev phone upright 2026-11-19; now above or below the field)
        Runnable rows = () -> {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            mapField.setDropDownHeight(Math.min(Math.round(240 * dm.density), dm.heightPixels / 3));
        };
        rows.run();
        Runnable all = () -> {
            rows.run();   // (a turn changes the screen's height)
            maps.getFilter().filter(null, n -> { if (n > 0 && mapField.isShown()) mapField.showDropDown(); });
        };
        mapField.setOnClickListener(v -> all.run());
        mapField.setOnFocusChangeListener((v, focused) -> { if (focused) all.run(); });
        ((EditText) findViewById(R.id.edMesaUrl)).setText(Prefs.mesaUrl);
        CheckBox alt = findViewById(R.id.cbZink);
        alt.setChecked("zink".equals(Prefs.mesaDriver) || "llvmpipe".equals(Prefs.mesaDriver));
        if (Prefs.EMULATOR_BUILD) {   // no Adreno: GPU via virgl, or CPU rendering for comparison
            alt.setText(R.string.cb_llvmpipe);
            findViewById(R.id.edMesaUrl).setEnabled(false);
        }
        ((CheckBox) findViewById(R.id.cbCompat45)).setChecked(Prefs.forceCompat45);
        ((CheckBox) findViewById(R.id.cbAudio)).setChecked(Prefs.audio);
        ((CheckBox) findViewById(R.id.cbRtsTouch)).setChecked(Prefs.rtsTouch);
        ((CheckBox) findViewById(R.id.cbTurnWithPhone)).setChecked(Prefs.turnWithPhone);
        ((CheckBox) findViewById(R.id.cbPortrait)).setChecked(Prefs.portrait);
        ((CheckBox) findViewById(R.id.cbLandDock)).setChecked(Prefs.landDock);
        ((CheckBox) findViewById(R.id.cbCaptureShortcuts)).setChecked(Prefs.captureShortcuts);
        ((android.widget.RadioGroup) findViewById(R.id.rgFpsCap)).check(
                Prefs.fpsCap == 30 ? R.id.rbFps30 : Prefs.fpsCap == 60 ? R.id.rbFps60 : R.id.rbFpsNone);
        ((android.widget.RadioGroup) findViewById(R.id.rgMapCap)).check(
                Prefs.mapCapMb == 5120 ? R.id.rbMap5 : Prefs.mapCapMb == 0 ? R.id.rbMapNone : R.id.rbMap3);
        mapCapLabel();
        ((android.widget.RadioGroup) findViewById(R.id.rgRenderScale)).check(
                Prefs.renderScale == 85 ? R.id.rbRender85 : Prefs.renderScale == 70 ? R.id.rbRender70
                        : Prefs.renderScale == 0 ? R.id.rbRenderNative : R.id.rbRender100);
        ((CheckBox) findViewById(R.id.cbUpscale)).setChecked(Prefs.upscale);
        ((CheckBox) findViewById(R.id.cbUpscaleCompare)).setChecked(Prefs.upscaleCompare);
        ((CheckBox) findViewById(R.id.cbLateDrop)).setChecked(Prefs.lateDrop);
        ((CheckBox) findViewById(R.id.cbLobbyBridge)).setChecked(Prefs.lobbyBridge);
        ((CheckBox) findViewById(R.id.cbAutoLobby)).setChecked(Prefs.autoLobby);
        ((CheckBox) findViewById(R.id.cbAutoUpdate)).setChecked(Prefs.autoUpdate);
        ((CheckBox) findViewById(R.id.cbPhoneEngine)).setChecked(Prefs.phoneEngine);
        ((CheckBox) findViewById(R.id.cbNoSeccomp)).setChecked(Prefs.noSeccomp);
        ((CheckBox) findViewById(R.id.cbVerboseX)).setChecked(Prefs.verboseX);
    }

    private boolean settingsLoaded;
    /** Every setting is kept as it is changed (there is no Save button); what is typed, as its page or the launcher is left. */
    private void saveAsChanged(View v) {
        settingsLoaded = true;
        if (v instanceof android.widget.RadioGroup) ((android.widget.RadioGroup) v).setOnCheckedChangeListener((g, id) -> saveSettings());
        else if (v instanceof CheckBox) ((CheckBox) v).setOnCheckedChangeListener((b, on) -> saveSettings());
        else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) saveAsChanged(g.getChildAt(i));
        }
    }

    private void saveSettings() {
        if (!settingsLoaded) return;
        EditText workers = findViewById(R.id.edWorkers);
        try {
            int n = Integer.parseInt(workers.getText().toString().trim());
            if (n < 1) throw new NumberFormatException();
            Prefs.workerThreads = n;
        } catch (NumberFormatException e) {   // (only this one: giving up here lost the screen's other changes too)
            workers.setText(String.valueOf(Prefs.workerThreads));
            Toast.makeText(this, "Worker threads: a number from 1, kept " + Prefs.workerThreads, Toast.LENGTH_SHORT).show();
        }
        String map = ((EditText) findViewById(R.id.edMap)).getText().toString().trim();
        if (map.isEmpty()) ((EditText) findViewById(R.id.edMap)).setText(Prefs.mapName);   // (no game starts on no map)
        else {
            if (!map.equals(Prefs.mapName)) Prefs.mapChosen = true;   // (the player's from now on, also on an 8 GB phone)
            Prefs.mapName = map;
        }
        // (the field wraps: an Enter typed in it is no part of the address, nor is any space)
        EditText mesaField = findViewById(R.id.edMesaUrl);
        String mesa = mesaField.getText().toString().replaceAll("\\s", "");
        if (mesa.isEmpty() && !Prefs.EMULATOR_BUILD) mesaField.setText(Prefs.mesaUrl);   // (none is the emulator's: CPU drawing)
        else Prefs.mesaUrl = mesa;
        boolean alt = ((CheckBox) findViewById(R.id.cbZink)).isChecked();
        Prefs.mesaDriver = Prefs.EMULATOR_BUILD ? (alt ? "llvmpipe" : "virpipe") : (alt ? "zink" : "kgsl");
        Prefs.forceCompat45 = ((CheckBox) findViewById(R.id.cbCompat45)).isChecked();
        Prefs.audio = ((CheckBox) findViewById(R.id.cbAudio)).isChecked();
        Prefs.rtsTouch = ((CheckBox) findViewById(R.id.cbRtsTouch)).isChecked();
        Prefs.turnWithPhone = ((CheckBox) findViewById(R.id.cbTurnWithPhone)).isChecked();
        Prefs.portrait = ((CheckBox) findViewById(R.id.cbPortrait)).isChecked();
        Prefs.landDock = ((CheckBox) findViewById(R.id.cbLandDock)).isChecked();
        Prefs.captureShortcuts = ((CheckBox) findViewById(R.id.cbCaptureShortcuts)).isChecked();
        int cap = ((android.widget.RadioGroup) findViewById(R.id.rgFpsCap)).getCheckedRadioButtonId();
        Prefs.fpsCap = cap == R.id.rbFps30 ? 30 : cap == R.id.rbFps60 ? 60 : 0;
        int maps = ((android.widget.RadioGroup) findViewById(R.id.rgMapCap)).getCheckedRadioButtonId();
        Prefs.mapCapMb = maps == R.id.rbMap5 ? 5120 : maps == R.id.rbMapNone ? 0 : 3072;
        int res = ((android.widget.RadioGroup) findViewById(R.id.rgRenderScale)).getCheckedRadioButtonId();
        Prefs.renderScale = res == R.id.rbRender85 ? 85 : res == R.id.rbRender70 ? 70 : res == R.id.rbRenderNative ? 0 : 100;
        Prefs.upscale = ((CheckBox) findViewById(R.id.cbUpscale)).isChecked();
        Prefs.upscaleCompare = ((CheckBox) findViewById(R.id.cbUpscaleCompare)).isChecked();
        Prefs.lateDrop = ((CheckBox) findViewById(R.id.cbLateDrop)).isChecked();
        Prefs.lobbyBridge = ((CheckBox) findViewById(R.id.cbLobbyBridge)).isChecked();
        Prefs.autoLobby = ((CheckBox) findViewById(R.id.cbAutoLobby)).isChecked();
        Prefs.autoUpdate = ((CheckBox) findViewById(R.id.cbAutoUpdate)).isChecked();
        Prefs.phoneEngine = ((CheckBox) findViewById(R.id.cbPhoneEngine)).isChecked();
        Prefs.noSeccomp = ((CheckBox) findViewById(R.id.cbNoSeccomp)).isChecked();
        Prefs.verboseX = ((CheckBox) findViewById(R.id.cbVerboseX)).isChecked();
        Prefs.save(this);
        deviceView.setText(deviceSummary());
    }
}
