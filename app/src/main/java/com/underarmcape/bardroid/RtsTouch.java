package com.underarmcape.bardroid;

import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;

import com.termux.x11.LorieView;
import com.termux.x11.MainActivity;
import com.termux.x11.input.InputStub;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Finger gestures on the game screen, made for an RTS. Termux:X11's touch modes are for desktops (a pinch magnifies
 * the Android view and nothing pans the map), so fingers are handled here and everything else (mouse, stylus,
 * touchpad, keyboard) stays with Termux:X11:
 *
 *   tap                  left click (select, buttons, place a building); a quick second tap is a double click (BAR:
 *                        the unit's type on screen); a quick third tap selects that type on the whole map
 *   drag                 pan: the map follows the finger, and keeps gliding after a flick. A drag that starts on the
 *                        game's interface (minimap, sliders, windows) is a left drag instead; up or down in one of
 *                        BAR's windows (Settings, key bindings, ...) it scrolls (the mouse wheel), sideways a left drag
 *   tap, then drag       left drag: box select
 *   long press           right button: lift = right click (move/attack order), keep dragging = right drag (formation)
 *   two-finger tap       right click at the first finger
 *   two fingers          move = pan, pinch = zoom about the pinch (in the lobby: the mouse wheel, which scrolls),
 *                        twist = rotate the camera
 *   two fingers up/down  tilt the camera (both fingers moving up or down together, however they sit)
 *   two fingers held     (half a second, a buzz) then swiped: up = select all own units, down = deselect, left = stop,
 *                        right = fight (attack-move: the next tap places it)
 *   three-finger tap     speak to chat (VoiceChat: "SPEAK TO CHAT", the words sent; nothing said, nothing sent), once
 *                        it is clear no second tap follows
 *   three-finger double tap  show / hide the keyboard
 *   a sideways swipe while speak to chat listens: the chat's channel (allies, everyone, spectators), kept
 *   three-finger swipe   up = overview of the whole map, down = the camera to the commander, selected (dead: the
 *                        constructor selected last; out of the overview too); left / right = previous / next idle builder
 *   three fingers held   (most of a second, a buzz) the layout editor opens or closes (bardroid_layout.lua)
 * Actions go to the widget as "act <name>" lines (not in the lobby).
 * A building picked in the app's build menu (bardroid_buildmenu.lua: its page strip then shows ONE, LINE, GRID and
 * BORDER, and a big green PLACE button with rotate and cancel lies over the order menu; Kailil, 2026-10-28): a tap on
 * the map picks the spot (the building shows there), a tap on PLACE builds it there and the building stays picked
 * (Shift held for the click); with LINE, GRID or BORDER a drag on the map lays out BAR's own line, filled area or
 * hollow ring of them at once (the engine's build drag with Shift, Shift+Alt or Shift+Alt+Ctrl held).
 * With ONE (Kailil, 2026-10-29) a drag on the map does not pan: the building follows the finger. Once one waits there,
 * a later drag anywhere nudges it (half the finger's way, a small joystick), a tap elsewhere moves it there (unless a
 * second tap follows), a double tap sends it (with none waiting: places it at the double tap and sends it). A finger
 * held still for a breath on a building it placed or nudged (or a drag that starts on the waiting building) turns it
 * into a GRID (a buzz as for the three-finger gestures, "GRID" shown over it): the drag draws the grid from it, PLACE
 * or a double tap sends it (BAR's own build drag with Shift+Alt, replayed between its two corners).
 * The X pointer is hidden while two or more fingers are down. Off the map (the void past its edge) fingers work as on
 * it: the map-edge rules of 2026-10-26 (taps off the map clicking nothing, drags anchored mid-screen) are gone (Kailil,
 * 2026-10-27: they made the edge "wonky" and the interface over the void untouchable; edge navigation comes later).
 *
 * Camera moves go to bardroid_touch.lua in the game through files (BAR's sandbox gives user widgets no sockets); the
 * widget answers through bardroid_hover.txt whether the pointer is over the game's interface.
 */
final class RtsTouch {
    private static final long LONG_PRESS_MS = 450, MULTI_TAP_MS = 500;
    private static final long HOVER_WAIT_MS = 250;            // a drag waits this long at most for the widget's answer
    private static final long HOVER_STALE_MS = 5000;          // older answers: the widget is not running (it writes every 2 s)
    private static final long LOG_RESTART_BYTES = 256 * 1024;
    private static final double ZOOM_STEP = Math.log(1.12);   // one wheel click per 12% change in finger distance
    private static final float WHEEL_CLICK = 120;              // Termux:X11 scroll units per wheel click
    private static final double ROTATE_START = Math.toRadians(8);   // twist before the camera starts to turn
    private static final long FLING_FRAME_MS = 16;
    private static final float FLING_DECAY = 0.92f;            // velocity kept per fling frame
    private static final long TWO_HOLD_MS = 450;               // two fingers held still this long: the swipe menu
    private static final long THREE_HOLD_MS = 800;             // three fingers held still this long: the layout editor
    private static final long THREE_DOUBLE_MS = 350;           // a second three-finger tap this soon: the keyboard
    // A second finger this soon after the first is one two-finger gesture even if the first already slid a little
    // (fingers never land together; the first one's slide used to lock the gesture into pan/zoom: no tilt)
    private static final long JOIN_MS = 250;
    private static final float TILT_DECIDE_SLOPS = 3;          // how far the fingers may move before a tilt is ruled out
    private static final float SWIPE_SCREEN = 0.08f;           // a swipe: this much of the screen's shorter side
    // A dragged building moves by part of the finger's way, little at first (Kailil, 2026-11-11: "keep the sensitivity
    // curve very low at first. So I can do very fine control"): NUDGE_FINE of it near where the drag began, rising
    // smoothly to NUDGE_FAR once the finger is NUDGE_RAMP of the screen's shorter side away
    private static final float NUDGE_FINE = 0.12f, NUDGE_FAR = 0.6f, NUDGE_RAMP = 0.25f;
    private static final long GRID_KEYS_MS = 100;              // a GRID placed: Shift+Alt held this much longer
    private static final long GRID_CANCEL_MS = 250;            // a GRID cancelled: the button let go this much later
    private static final long QUEUE_LOOK_MS = 150;             // after a touch: QUEUE looked up again

    private enum State { IDLE, PENDING, DRAG_WAIT, PAN, LEFT_DRAG, RIGHT_HOLD, SNAP_HOLD, MULTI_PENDING, TWO_FINGER, TILT,
        TWO_HOLD, THREE, PLACE_DRAG, NUDGE, GRID_DRAG, SCROLL, VOICE_SWIPE, PAD, DOCK_SCROLL, CIRCLE, DGUN, CAM, DONE }

    // The long press's forgiving aim (Kailil, 2026-11-24: "if im not pixel perfect with my single finger hold on the
    // unit, it just issues a move command close to the unit i want guarded"). Each touch on the map asks the widget what
    // lies within a finger's reach ("snapask <n> <x> <y> <r>", bardroid_touch.lua SNAP), which answers in
    // bardroid_snap.txt ("<n> <sx> <sy> unit|feature|mex" or "<n> none"). A long press with a target holds it
    // (SNAP_HOLD, a gold ring on it, "snap on"): let go there, the right click goes onto the target (BAR's own smart
    // order: guard, repair, attack, reclaim) or a mex is queued on the free spot ("snapmex"); moved on past SNAP_DRAG
    // slops, it is BAR's right drag from the finger as before (a path). (snapFile: with the other files below)
    private static final float SNAP_MM = 6f;     // a finger's reach: this far (on the display) from a target's edge
    private static final float SNAP_DRAG = 2f;   // slops the finger goes before a held target becomes a path
    private int snapSeq;                         // this touch's question
    private float snapX, snapY;                  // X screen pixels: the held target
    private boolean snapMex;                     // ... a free metal spot: a mex queued on the lift

    // The camera knob and edge rails (bardroid_camctl.lua writes bardroid_camctl.txt: "knob", "zoom", "turn" rects in X
    // screen pixels, "none" when neither shows; Kailil, 2026-11-19: a way "to zoom out and in with one finger. and
    // rotate", both offered systems built for his test). A touch that comes down on one is the camera's (CAM) until it
    // lifts: the knob's first slide decides, up or down zooms and sideways turns (the dock pad's dead zones and gains);
    // the zoom rail zooms by the finger's way along it, the turn rail turns. The pointer stays where it was, hidden.
    private static final int CAM_KNOB = 0, CAM_ZOOM = 1, CAM_TURN = 2;
    private float[] camKnob, camZoom, camTurn;   // (the last read; null: not shown)
    private long camReadAt, camModified;
    private int camKind = -1;
    private PadMove camMove = PadMove.NONE;
    private float camX, camY;   // view pixels: the finger at the last camera line
    // Kailil, the same day: "slower speed means less movement. faster means more. so I can have fine adjustments": each
    // step scaled by the finger's speed (screen heights a second, smoothed), CAM_SPEED_REF giving the dock pad's own gain,
    // between CAM_GAIN_MIN and CAM_GAIN_MAX; times the Settings' sensitivity ("gain" in the file)
    private static final float CAM_SPEED_REF = 0.6f, CAM_GAIN_MIN = 0.12f, CAM_GAIN_MAX = 4f;
    // the zoom rail's floor: half the dock pad's gain (on the dev phone a slow drag over 60 % of the rail, 2.4 s, zoomed
    // x0.946 at the old floor; the fast one, x0.56, stays the larger)
    private static final float CAM_ZOOM_GAIN_MIN = 0.5f;
    private static final float CAM_TAP_PX = 30;   // a touch on the knob or a rail that moved no more: a tap on the map
    private float camGain = 1f, camSpeed;
    private long camT;   // the event time of the last camera line

    // The portrait dock (bardroid_portrait.lua writes bardroid_dock.txt: its rects in X screen pixels and its mode).
    // Kailil, 2026-11-09: the dock "function as a camera movement pad to pan and zoom around the map ... double tap hold
    // finger on second tap and drag up or down to zoom ... Double tap hold on second tap left or right is rotation ...
    // larger dead zone than the rest. single finger hold and drag in any direction is the camera panning. Tripple tap
    // hold on third tap up or down is tilt camera ... if I single tap, the ui at the bottom, then I can interact with
    // the ui". In "pad" mode a touch there moves the camera (PAD); a lone tap asks the widget for its menu ("act
    // dock_menu", once no second tap follows). In "menu" mode taps click the dock, an up or down drag on one of its
    // halves scrolls it (dockscroll / dockfling: the widget snaps to whole rows), and a drag on the game above is BAR's
    // box selection ("act dock_select_start / end": the dock shows its unit filters; a second finger on the dock
    // meanwhile picks one, "docktap x y").
    // (circle: the dock's selection style is CIRCLE, the pad's area selection by finger: "dockcircle x y r" lines from
    // where the finger came down out to it, the widget picks the units in it; else BAR's box)
    // (draw: Move, Fight, Patrol or Attack is armed, or a preset: a drag on the game draws their path or line, BAR's own
    // right drag (cmd_customformations2: a path for one unit, a formation line for more), at once and in either mode;
    // Kailil, 2026-11-09: paths drawn "by dragging my finger in the top half". With units merely picked a drag pans
    // and a press held, then a drag, is the path (longPress: the right button down; Kailil, 2026-11-13, "Pan, hold for
    // paths"). A tap then a drag still selects.)
    // (dgun: the pad's D-gun mode on the dock, Kailil 2026-11-09: "the controller mod dgun method where a two joy sticks
    // appear and a big red fire button ... in the corner ... to cancel": stickL, stickR (x, y, radius), fire, cancel)
    private static final class Dock {
        float[] all, left, right, groups, stickL, stickR, fire, cancel, map;
        float[] gap;   // (unfolded: the game between the dock's two blocks, "gap": a drag there keeps its point, aboveDock)
        float[] fire2;   // (the D-gun mode floating sideways: a FIRE beside each stick, fire the left one)
        // the build options and the selection row (INSERT, QUEUE): their first tap acts though the dock is the camera pad
        // (bardroid_portrait.lua, a "live" line each)
        final java.util.List<float[]> live = new java.util.ArrayList<>();
        float[] ping;   // the home grid's PING: held, a spoken ping's label; tapped twice, speak to chat (pingTap)
        String back;    // Android's Back (the "back" line, back()): at the home grid "quit" or "lobby"; "dock": the dock puts away
        boolean menu, circle, draw, dgun, dgunAuto;
        boolean area;   // an area order armed (Area Mex, Reclaim...): a drag on the game draws its circle, "draw 2"
        boolean areaOnly;   // ... one that takes only an area (Area Mex), "draw 3": a tap on the map waits for a drag
    }
    private Dock dockCache;
    private long dockReadAt, dockModified;
    private boolean inDock;                          // this touch began on the dock
    private int padTaps, padTapCount;                // the dock: taps just before this touch / counted after it
    private long padTapUpAt;
    private float padTapX = -1, padTapY;             // view pixels: the last tap on the dock
    private enum PadMove { NONE, PAN, ZOOM, ROTATE, TILT }
    private PadMove padMove = PadMove.NONE;
    private float padX, padY;                        // view pixels: the finger at the last camera line
    private String dockSide;                         // a menu-mode scroll: "left" or "right"
    private boolean dockSelecting;                   // a menu-mode drag on the game: a box selection
    private boolean shapeDragging;                   // a LINE, GRID or BORDER drag (startShapeDrag)
    private boolean areaDragging;                    // an area order's circle drawn (startAreaDrag)
    private Runnable areaTapLater;                   // a tap's click held for a drag, Area Mex armed (holdAreaTap)
    private boolean areaTapHeld;                     // ... and this touch, near it, decides it (startAreaDrag drops it)
    private float areaTapX, areaTapY;                // (view pixels)
    private long areaTapAt;
    private static final float PAD_PAN_GAIN = 1.3f;            // the map moves this much more than the finger
    private static final float PAD_ZOOM_PER_SCREEN = 3.0f;     // a drag the screen's height up: e^3 times closer
    private static final float PAD_ROTATE_DEAD = 3f;           // slops a sideways drag goes before it rotates (Kailil:
                                                               // "a larger dead zone than the rest"; zoom, tilt: 1)
    private static final float PAD_ROTATE_PER_WIDTH = (float) Math.PI;   // a drag across the screen: half a turn
    private final Runnable padSingleTap = () -> {   // (with a key tick as the menu opens: the dock's buttons take taps)
        padTapCount = 0;
        act("dock_menu");
        view().performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    };
    // of the view's height: one wheel step in BAR's windows (BAR's Settings: ~3.5 rows a step; at 0.045 the list ran
    // 1.7 times as far as the finger, dev phone)
    private static final float SCROLL_STEP = 0.08f;
    private float scrollY;                                      // a SCROLL's finger height at its last wheel step

    private final MainActivity activity;
    private final float slop, minFling;
    private final long doubleTapMs = ViewConfiguration.getDoubleTapTimeout();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler io;
    private final HandlerThread ioThread = new HandlerThread("touch-io");
    private final File widgetDir = new File(BarApp.get().paths().bar, "LuaUI/Config");   // the game's write dir
    // BAR's lobby over the game (the top bar's Lobby button): bardroid_touch.lua writes "1" or "0" as BAR tells its
    // widgets ("LobbyOverlayActive"); fingers there hide the pointer as in the lobby (lobbyOverlay)
    private final File overlayFile = new File(widgetDir, "bardroid_overlay.txt");
    private boolean overlayLast;
    private long overlayAt;
    private final File touchLog = new File(widgetDir, "bardroid_touch.txt");
    private final File screenFile = new File(widgetDir, "bardroid_screen.txt");
    private final File hoverFile = new File(widgetDir, "bardroid_hover.txt");
    private final File placeFile = new File(widgetDir, "bardroid_place.txt");
    private final File dockFile = new File(widgetDir, "bardroid_dock.txt");          // the portrait dock (above)
    private final File camFile = new File(widgetDir, "bardroid_camctl.txt");         // the camera knob and rails (above)
    private final File snapFile = new File(widgetDir, "bardroid_snap.txt");          // the long press's aim (above)
    private final File inputFile = new File(widgetDir, "bardroid_input.txt");        // InputMode.line, for a game that starts
    private final File controlsFile = new File(widgetDir, "bardroid_controls.txt");  // the switch in BAR's settings (controls)
    private int[] heldKeys = {};                     // modifier keys held for a building's tap or drag
    private FileOutputStream log;
    private long logBytes;

    private State state = State.IDLE;
    private int firstId;
    private float downX, downY, curX, curY;         // first finger, view pixels
    private float panX, panY;                       // where the last pan line ended
    private boolean secondTap;                      // this touch follows a tap: a drag selects
    private long downTime;
    private VelocityTracker velocity;
    private final SparseArray<float[]> starts = new SparseArray<>();
    private int maxFingers;
    private int idA, idB;                           // the two fingers of a two-finger gesture
    private float lastCx, lastCy, lastDist;         // two-finger gesture, view pixels
    private double zoomAcc, lastAngle, rotateAcc;
    private boolean rotating;
    private float lastTapX = -1, lastTapY;          // X screen pixels
    private long lastTapTime;
    private float doubleTapX = -1, doubleTapY;      // the last double click (a third tap: the type on the whole map)
    private long doubleTapTime;
    private boolean joinedPan;                      // this two-finger gesture began as a one-finger pan: no tap
    private float flingX, flingY, flingVx, flingVy; // view pixels, pixels per second
    private boolean cursorHidden, cursorWanted = true;
    private boolean cursorOnDock;   // a finger's last touch ended on the dock: the pointer rests there (showCursor)
    private boolean fingersLast, cursorSynced;      // the last input was a finger (source "touch"); showCursor
    // One building picked with ONE (startPlaceDrag): at this touch's start, and where the finger last came to rest
    private boolean placingOne, waitingAtDown;
    private float moveX, moveY;       // view pixels: the last move sent
    private float nudgeFromX, nudgeFromY;           // view pixels: where a building's drag began (its gain, nudgeTo)
    private float ptrX, ptrY;                       // X screen pixels: the pointer, moved with a dragged building
    private boolean gridHeld;                       // a GRID: the left button down with Shift+Alt until PLACE
    private float gridX, gridY;                     // ... and the pointer, its far corner (X screen pixels)
    private float gridStartX, gridStartY;           // ... and its first corner, where the button went down
    private volatile boolean queueWanted;           // QUEUE is on (bardroid_pad.txt)
    private boolean queueHeld;                      // Shift held down for it (UI thread)
    private volatile boolean insertWanted;          // the dock's INSERT is on (bardroid_pad.txt "insert 1")
    private boolean insertHeld;                     // numpad* held down for it, BAR's CommandInsert (UI thread)
    // QUEUE and INSERT both on ("alt 1"): Shift and Alt held, BAR's own (Kailil, 2026-11-13: "Allow insert and queue to be
    // toggled on at the same time. It should engage the hold shift and alt vanilla behavior to allow me to send multiple
    // builders to build a grid starting at separate places")
    private volatile boolean altWanted;
    private boolean altHeld;                        // Alt held down for it (UI thread)
    private volatile long padAt;                    // bardroid_pad.txt last read
    // A tap with a building waiting moves it only once no second tap follows (a double tap sends the waiting one)
    private Runnable placeTapLater;
    private float placeTapX = -1, placeTapY;        // view pixels: the last tap with ONE picked, for the double tap
    private long placeTapAt = -1;
    private float[] placeTapSpot;                   // X screen pixels: where that tap put the building

    // What the game's widget says is under a point (bardroid_hover.txt)
    // (HOVER_SCROLL: one of BAR's windows is open, whose lists and text scroll with the mouse wheel only)
    // (HOVER_TAP: one of BAR's button panels that answer no IsAbove, bardroid_touch.lua's WG.BarDroidTapPanels: a tap
    // there is a click and hides the pointer as on the interface, a drag pans as on the map, a building picked is not
    // placed there)
    private static final int HOVER_UNKNOWN = -1, HOVER_MAP = 0, HOVER_INTERFACE = 1, HOVER_SCROLL = 2, HOVER_TAP = 3;

    private static final long GRID_ON_BUILDING_MS = 1000;   // a finger still on the waiting building: a GRID this late
    /** A finger still on the waiting building for GRID_ON_BUILDING_MS: a GRID from it (longPress waits for this). */
    private final Runnable gridOnBuilding = () -> {
        if (state != State.PENDING || gridHeld || !placingOne) return;
        moveX = curX; moveY = curY;
        startGrid();
    };

    /** Whether view point (x, y) is on the waiting building (its spot and size in the place file). */
    private boolean onWaitingBuilding(float vx, float vy) {
        Place p = waitingAtDown ? place() : null;
        if (p == null || p.spot == null) return false;
        float r = Math.max(p.spotR, slop * xPerViewPixel()) * 1.3f;
        return Math.hypot(toX(vx) - p.spot[0], toY(vy) - p.spot[1]) <= r;
    }

    private final Runnable longPress = () -> {
        if (state != State.PENDING || gridHeld) return;
        if (onPing(downX, downY)) {   // PING held: what is said next labels the ping the map's next tap drops (Kailil,
            // 2026-11-12: "Holding the ping button should allows me to engage drop a ping with a voice chat text assigned
            // to it. Like the vanilla game behavior how you can send a ping with words")
            state = State.DONE;
            view().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            act("dock_voiceping");
            if (this.voicePing != null) this.voicePing.run();   // (this.: declared further down)
            return;
        }
        // (LINE, GRID or BORDER picked: a press held on the map starts that shape there, held as ONE's GRID is: the
        // finger's way its far corner, PLACE lets go. It went on to the right button below, a right click, and BAR put
        // the building away; Kailil, 2026-11-20: "When i attempt too hold tap after selecting line or border, it doesn't
        // behave properly")
        String shape = shapePicked();
        if (shape != null && hoverAt(downX, downY) == HOVER_MAP) {
            moveX = curX; moveY = curY;
            startGrid(shape);
            return;
        }
        if (placingOne && hoverAt(downX, downY) == HOVER_MAP) {   // (BAR: a right click would put the building away)
            // (a finger settled on the waiting building is how fine placing starts: a GRID there only after a full
            // GRID_ON_BUILDING_MS still; Kailil, 2026-11-12: "never ever initiate a grid command if im fine tuning")
            if (onWaitingBuilding(downX, downY)) {
                ui.postDelayed(gridOnBuilding, GRID_ON_BUILDING_MS - LONG_PRESS_MS);
                return;
            }
            moveX = curX; moveY = curY;
            startGrid();
            return;
        }
        float[] snap = !inDock && hoverAt(downX, downY) == HOVER_MAP ? snapTarget() : null;
        if (snap != null) {   // (a unit, wreck or free metal spot within a finger's reach: held, given on the lift)
            state = State.SNAP_HOLD;
            snapX = snap[0]; snapY = snap[1]; snapMex = snap[2] > 0;
            view().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            view().sendMouseEvent(snapX, snapY, InputStub.BUTTON_UNDEFINED, false, false);   // (BAR's cursor on it)
            send("snap on");
            return;
        }
        state = State.RIGHT_HOLD;
        view().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        press(downX, downY, InputStub.BUTTON_RIGHT, true);
    };

    /** This touch's question to the widget: what lies within a finger's reach of where it came down (SNAP_MM). */
    private void askSnap() {
        snapSeq++;
        float r = SNAP_MM * view().getResources().getDisplayMetrics().xdpi / 25.4f * xPerViewPixel();
        send(String.format(Locale.US, "snapask %d %.0f %.0f %.0f", snapSeq, toX(downX), toY(downY), r));
    }

    /** The widget's answer to this touch's question: {x, y (X screen pixels), 1 for a free metal spot else 0}, or null. */
    private float[] snapTarget() {
        String t = readSmall(snapFile);
        String[] f = t == null ? new String[0] : t.trim().split(" ");
        if (f.length != 4 || !f[0].equals(Integer.toString(snapSeq))) return null;
        try {
            return new float[]{Float.parseFloat(f[1]), Float.parseFloat(f[2]), f[3].equals("mex") ? 1 : 0};
        } catch (NumberFormatException e) { return null; }
    }

    /** A held target let go of: the right click onto it, or the mex on its spot. */
    private void giveSnap() {
        if (snapMex) {
            send(String.format(Locale.US, "snapmex %d %d", snapSeq, queueWanted ? 1 : 0));
        } else {
            LorieView v = view();
            v.sendMouseEvent(snapX, snapY, InputStub.BUTTON_UNDEFINED, false, false);
            v.sendMouseEvent(snapX, snapY, InputStub.BUTTON_RIGHT, true, false);
            v.sendMouseEvent(snapX, snapY, InputStub.BUTTON_RIGHT, false, false);
        }
        send("snap go");
    }

    /** Two fingers held still: the next swipe picks an action (twoHoldSwipe). */
    private final Runnable twoHold = () -> {
        if (state != State.MULTI_PENDING || maxFingers != 2) return;
        state = State.TWO_HOLD;
        view().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    };

    /** Three fingers held still: the layout editor opens or closes (bardroid_layout.lua). */
    private final Runnable threeHold = () -> {
        if (state != State.MULTI_PENDING || maxFingers != 3) return;
        state = State.DONE;
        view().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        act("hud");
    };

    /** The game has not said in time whether the drag started on its interface: pan. */
    private final Runnable hoverTimeout = () -> {
        if (state == State.DRAG_WAIT && !startPlaceDrag()) startPan();   // (ONE picked: a drag never pans)
    };

    private final Runnable fling = new Runnable() {
        @Override public void run() {
            float dt = FLING_FRAME_MS / 1000f;
            float dx = flingVx * dt, dy = flingVy * dt;
            sendPan(flingX, flingY, flingX + dx, flingY + dy);
            flingVx *= FLING_DECAY; flingVy *= FLING_DECAY;
            if (Math.hypot(flingVx, flingVy) >= minFling / 4) ui.postDelayed(this, FLING_FRAME_MS);
            else gliding = false;
        }
    };
    // The map gliding after a flick, and whether this touch stopped it while it still moved fast: then the touch, lifted
    // as a tap, is no click (it deselected the units on the ground under it, and opened the dock's menu on the pad; a
    // flick and a tap to stop the camera, dev phone 2026-11-11)
    private boolean gliding, glideStopped;

    RtsTouch(MainActivity activity) {
        this.activity = activity;
        ViewConfiguration vc = ViewConfiguration.get(activity);
        slop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity() * 4;
        ioThread.start();
        io = new Handler(ioThread.getLooper());
        io.post(this::restartLog);
        wasPad = InputMode.PAD.equals(input.mode());
        controlsSeen = controlsFile.lastModified();
        writeInput();
    }

    /** A new, empty touch log (the widget sees it shrink and reads from the start). */
    private void restartLog() {
        try {
            if (log != null) log.close();
            //noinspection ResultOfMethodCallIgnored
            widgetDir.mkdirs();
            new FileOutputStream(touchLog, false).close();   // (emptied: the widgets see it shrink)
            // appended (O_APPEND), not written at this stream's own offset: a test widget's own lines in the same log
            // (tools/lobby-touch-test, touch-phone-test) were overwritten in place under the reading widget's position,
            // and the app's next lines with them: the lobby's D-pad lost its first presses (dev phone, 2026-11-09)
            log = new FileOutputStream(touchLog, true);
            logBytes = 0;
        } catch (IOException e) { Log.e("touch", "touch log", e); log = null; }
    }

    private int screenW, screenH, hz;

    /**
     * The X screen changed size or the display its refresh rate (a foldable folded or unfolded): the widget picks
     * BAR's interface scale for the screen. The file stays, so a game that is still loading picks it up too.
     */
    void screenSize(int w, int h, int refreshHz) {
        if (w <= 0 || h <= 0 || (w == screenW && h == screenH && refreshHz == hz)) return;
        Log.i("display", "X screen " + w + "x" + h + ", display " + refreshHz + " Hz");   // fold/unfold steps
        screenW = w; screenH = h; hz = refreshHz;
        // 0: the widget leaves VSync alone. libbardroid_pace.so caps the frame rate; with vblank_mode=0 Mesa ignores
        // the swap interval, and the widget re-setting VSync at each 60/120 Hz switch only rewrote springsettings.cfg.
        int cap = 0;
        byte[] line = (w + " " + h + " " + refreshHz + " " + cap + "\n").getBytes(StandardCharsets.US_ASCII);
        io.post(() -> {
            File tmp = new File(widgetDir, "bardroid_screen.tmp");
            try {
                //noinspection ResultOfMethodCallIgnored
                widgetDir.mkdirs();
                try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(line); }
                if (!tmp.renameTo(screenFile)) throw new IOException("rename " + tmp);   // the widget never sees half a line
            } catch (IOException e) { Log.e("touch", "screen file", e); }
        });
    }

    void close() {
        ui.removeCallbacksAndMessages(null);   // (also a tap still waiting for the game's answer: tapBuilding)
        for (MotionEvent m : heldTouches) m.recycle();
        heldTouches.clear();
        replayLater = false;
        ui.removeCallbacks(fling);
        ui.removeCallbacks(longPress); ui.removeCallbacks(gridOnBuilding);
        ui.removeCallbacks(hoverTimeout);
        ui.removeCallbacks(twoHold);
        ui.removeCallbacks(threeHold);
        gridLetGo();
        releaseKeys();
        if (queueHeld) { queueHeld = false; view().sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, false); }
        if (insertHeld) { insertHeld = false; view().sendKeyEvent(0, KeyEvent.KEYCODE_NUMPAD_MULTIPLY, false); }
        if (altHeld) { altHeld = false; view().sendKeyEvent(0, KeyEvent.KEYCODE_ALT_LEFT, false); }
        io.post(() -> { try { if (log != null) log.close(); } catch (IOException ignored) {} });
        ioThread.quitSafely();
    }

    /** Finger touches on the touchscreen are ours (and the rest of a gesture we started). */
    boolean handles(MotionEvent e) {
        if (state != State.IDLE && state != State.DONE) return true;
        return Prefs.rtsTouch && e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && e.getToolType(e.getActionIndex()) == MotionEvent.TOOL_TYPE_FINGER;
    }

    // The D-gun mode on the dock (Dock.dgun): each finger that lands on a stick moves it (its offset from the stick's
    // middle, out to its radius: -1..1, up negative as a pad's), the cancel corner acts as it is touched, FIRE as its
    // finger lets go (unless it swiped: full auto, below); "dgunsticks lx ly rx ry" lines to the widget (bardroid_portrait.lua hands them to bardroid_pad.lua's
    // D-gun mode). Where the host keeps user widgets from giving orders that mode picks BAR's D-gun or Move and asks the
    // app for a click at the point ("clickat"): PadGame makes it, gamepad or not (ControllerBridge ticks it in every
    // game). (A second click from here, 2026-11-09, made two: the shot lost, or fired and the commander deselected.)
    private final android.util.SparseArray<String> dgunRoles = new android.util.SparseArray<>();
    private String dgunSent = "";
    // Kailil, 2026-11-10: full auto "by holding fire button then swiping to the right": FIRE's finger, how far right it
    // has gone of the track beside FIRE (to the grid's right edge) as "dgunslide f" lines (-1: let go), at 0.92 of it
    // "act dgun_auto" once; and "the empty Gray space to let me zoom up and down. Or rotate. Not panning": the first
    // finger on none of the parts, its first slide decides (as the camera pad's after a tap): up or down zooms, sideways
    // (with the pad's larger dead zone) turns
    // (full auto on, the swipe goes left instead, to the cancel corner: at 0.92 of it "act dgun_auto_off"; Kailil,
    // 2026-11-10: "when you swipe left to disable auto, the animation doesn't work". "dgunslide f": right 0..1, left
    // below 0; "dgunslide off": let go)
    // (floating sideways, Kailil 2026-11-13: a FIRE beside each stick, fire2; each one's swipe goes towards the screen's
    // middle, the left FIRE's right, the right one's left, and turns full auto on, or off while it is on)
    private static final float DGUN_AUTO_AT = 0.92f;
    private int dgunFireId = -1, dgunCamId = -1;
    private float dgunFireX, dgunSlide = -1, dgunCamDownX, dgunCamDownY, dgunCamX, dgunCamY;
    private float[] dgunFireRect;   // (the FIRE held)
    private float dgunTrack;   // (its swipe's length, X pixels: a shot unless the finger went past a dead zone)
    private boolean dgunAutoSent, dgunSlideLeft, dgunTurnOff;
    private PadMove dgunCamMove = PadMove.NONE;

    private void dgunFireSlide(MotionEvent e, Dock d) {
        int p = dgunFireId < 0 ? -1 : e.findPointerIndex(dgunFireId);
        if (p < 0 || d == null || d.fire == null || d.right == null) return;
        float f;
        if (d.fire2 != null && dgunFireRect != null) {   // (floating: to the middle, a FIRE's width at least: on the
            // unfolded Fold7's 1192 wide screen the middle was 106 pixels away, a tap that moved 16 lost its shot)
            float mid = (d.all[0] + d.all[2]) / 2;
            float track = Math.max(slop * 4, Math.max(dgunFireRect[2] - dgunFireRect[0],
                    dgunSlideLeft ? dgunFireRect[0] - mid : mid - dgunFireRect[2]));
            dgunTrack = track;
            float gone = dgunSlideLeft ? dgunFireX - toX(e.getX(p)) : toX(e.getX(p)) - dgunFireX;
            f = Math.max(0, Math.min(1, gone / track));
        } else if (dgunSlideLeft) {
            float track = Math.max(slop * 4, d.fire[0] - (d.cancel != null ? d.cancel[2] : d.left[0]));
            dgunTrack = track;
            f = Math.max(0, Math.min(1, (dgunFireX - toX(e.getX(p))) / track));
        } else {
            float track = Math.max(slop * 4, d.right[2] - d.fire[2]);
            dgunTrack = track;
            f = Math.max(0, Math.min(1, (toX(e.getX(p)) - dgunFireX) / track));
        }
        if (Math.abs(f - dgunSlide) >= 0.02f || (f >= 1 && dgunSlide < 1)) {
            dgunSlide = f;
            send(String.format(Locale.US, "dgunslide %.2f", dgunSlideLeft ? -f : f));
        }
        if (f >= DGUN_AUTO_AT && !dgunAutoSent) {
            dgunAutoSent = true;
            act(dgunTurnOff ? "dgun_auto_off" : "dgun_auto");
            view().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }
    }

    /** FIRE's finger up: the shot (or full auto off) unless it swiped (a shot as it came down used the D-gun's
     *  energy before full auto could start, dev phone 2026-11-10); cancelled: none. */
    private void dgunFireUp(boolean shoot) {
        if (dgunFireId < 0) return;
        // (a tap's wobble is no swipe: under 15 % of the track, or twice the touch slop on a short one)
        if (shoot && !dgunAutoSent && dgunSlide * dgunTrack < Math.max(0.15f * dgunTrack, slop * 2 * xPerViewPixel()))
            act("dgun_fire");
        dgunFireId = -1;
        dgunFireRect = null;
        dgunSlide = -1;
        send("dgunslide off");
    }

    private void dgunCamera(MotionEvent e) {
        int p = dgunCamId < 0 ? -1 : e.findPointerIndex(dgunCamId);
        if (p < 0) return;
        float x = e.getX(p), y = e.getY(p);
        if (dgunCamMove == PadMove.NONE) {
            float ax = Math.abs(x - dgunCamDownX), ay = Math.abs(y - dgunCamDownY);
            if (ay > slop && ay >= ax) dgunCamMove = PadMove.ZOOM;
            else if (ax > PAD_ROTATE_DEAD * slop && ax > 1.5f * ay) dgunCamMove = PadMove.ROTATE;
            else return;
            dgunCamX = x;
            dgunCamY = y;
            return;
        }
        if (dgunCamMove == PadMove.ZOOM) {   // (as the camera pad's: down closer, up farther)
            float h = view().getHeight();
            float[] c = worldCentre();
            if (h > 0 && y != dgunCamY) send(String.format(Locale.US, "zoom %.5f %.1f %.1f",
                    Math.exp((y - dgunCamY) / h * PAD_ZOOM_PER_SCREEN), toX(c[0]), toY(c[1])));
        } else {
            float w = view().getWidth();
            if (w > 0 && x != dgunCamX) send(String.format(Locale.US, "rot %.4f", (x - dgunCamX) / w * PAD_ROTATE_PER_WIDTH));
        }
        dgunCamX = x;
        dgunCamY = y;
    }

    private static boolean inCircle(float[] c, float x, float y) {
        return c != null && Math.hypot(x - c[0], y - c[1]) <= c[2] * 1.25f;   // (a thumb a little off the ring: still it)
    }

    private void dgunSticks(MotionEvent e, Dock d, int leaving) {
        float lx = 0, ly = 0, rx = 0, ry = 0;
        for (int p = 0; p < e.getPointerCount(); p++) {
            if (p == leaving || d == null) continue;
            String role = dgunRoles.get(e.getPointerId(p));
            float[] c = "l".equals(role) ? d.stickL : "r".equals(role) ? d.stickR : null;
            if (c == null || c[2] <= 0) continue;
            float vx = (toX(e.getX(p)) - c[0]) / c[2], vy = (toY(e.getY(p)) - c[1]) / c[2];
            float len = (float) Math.hypot(vx, vy);
            if (len > 1) { vx /= len; vy /= len; }
            if ("l".equals(role)) { lx = vx; ly = vy; } else { rx = vx; ry = vy; }
        }
        String msg = String.format(Locale.US, "dgunsticks %.2f %.2f %.2f %.2f", lx, ly, rx, ry);
        if (!msg.equals(dgunSent)) { dgunSent = msg; send(msg); }
    }

    /** The dock's D-gun mode: true when this touch is its (see above). */
    private boolean dgunTouch(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
            Dock d = dock();
            int i = e.getActionIndex();
            float x = toX(e.getX(i)), y = toY(e.getY(i));
            if (d == null || !d.dgun || !inside(d.all, x, y)) return state == State.DGUN;
            if (a == MotionEvent.ACTION_DOWN) {
                cancelGesture();
                state = State.DGUN;
                dgunRoles.clear();
                dgunSent = "";
                dgunFireId = dgunCamId = -1;
            } else if (state != State.DGUN) {
                return false;   // (another gesture began above the dock: it keeps its fingers)
            }
            float[] fireAt = inside(d.fire, x, y) ? d.fire : inside(d.fire2, x, y) ? d.fire2 : null;
            String role = inCircle(d.stickL, x, y) ? "l" : inCircle(d.stickR, x, y) ? "r"
                    : fireAt != null ? "fire" : inside(d.cancel, x, y) ? "cancel" : "none";
            int id = e.getPointerId(i);
            dgunRoles.put(id, role);
            if (role.equals("fire")) {
                view().performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                if (dgunFireId < 0) {   // (its swipe: the track shows; the shot as it lets go, dgunFireUp)
                    dgunFireId = id;
                    dgunFireX = x;
                    dgunFireRect = fireAt;
                    dgunAutoSent = false;
                    dgunTurnOff = d.dgunAuto;
                    // (upright: right to full auto, left to end it; floating: towards the middle either way)
                    dgunSlideLeft = d.fire2 != null ? (fireAt[0] + fireAt[2]) / 2 > (d.all[0] + d.all[2]) / 2 : d.dgunAuto;
                    dgunSlide = 0;
                    send(dgunSlideLeft ? "dgunslide -0.00" : "dgunslide 0.00");
                } else {
                    act("dgun_fire");   // (a second finger on FIRE: at once)
                }
            } else if (role.equals("cancel")) act("dgun_cancel");
            else if (role.equals("none") && dgunCamId < 0) {
                dgunCamId = id;
                dgunCamDownX = e.getX(i);
                dgunCamDownY = e.getY(i);
                dgunCamMove = PadMove.NONE;
            }
            dgunSticks(e, d, -1);
            return true;
        }
        if (state != State.DGUN) return false;
        switch (a) {
            case MotionEvent.ACTION_MOVE: {
                Dock d = dock();
                dgunSticks(e, d, -1);
                dgunFireSlide(e, d);
                dgunCamera(e);
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                dgunSticks(e, dock(), e.getActionIndex());
                int id = e.getPointerId(e.getActionIndex());
                dgunRoles.remove(id);
                if (id == dgunFireId) dgunFireUp(true);
                if (id == dgunCamId) dgunCamId = -1;
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dgunRoles.clear();
                dgunSent = "dgunsticks 0.00 0.00 0.00 0.00";
                send(dgunSent);
                dgunFireUp(a == MotionEvent.ACTION_UP);
                dgunCamId = -1;
                state = State.IDLE;
                break;
            default:
                break;
        }
        return true;
    }

    // The lobby's text boxes (Kailil, 2026-11-19: "Allow double tap or tap on the chat in the lobby to allow you to ooen
    // the android keyboard to type. If you long press it shlukd enable voice tts system that we have built"): a tap is
    // a left click and a long press the right button there as everywhere, and bardroid_lobby_touch.lua, which sees
    // which of them landed on a text box, asks in bardroid_lobby_ask.txt: "keyboard <id>" (Android's keyboard up) or
    // "voice <id>" (speak to chat). Read for a few seconds after each touch; a new id only (the file outlives a lobby).
    // In a game the game's own text fields ask the same way (the Settings copy's search: bardroid_touch.lua's
    // WG.BarDroidAskKeyboard), read only for a second after a finger lifts (a tap's click goes out by then).
    private static final long LOBBY_ASK_WATCH_MS = 3000, GAME_ASK_WATCH_MS = 1000, LOBBY_ASK_STEP_MS = 50;
    private final File lobbyAskFile = new File(widgetDir, "bardroid_lobby_ask.txt");
    private long lobbyAskUntil, lobbyAskSeenAt = -1;
    private String lobbyAskDone;
    private boolean lobbyAskPosted;
    private final Runnable lobbyAskCheck = this::lobbyAskStep;

    private void lobbyAskWatch(boolean lift) {
        // (in a game, unless BAR's lobby is over it, only after a lift and for a second: every touch there ran the 3 s
        // of checks, mostly for nothing)
        // (overlayLast, as source() last read it: lobbyOverlay() here took its 250 ms read and source() then got the
        // old answer, the lobby's pointer state one touch late; review 2026-11-19. A touch's UP comes after its DOWN's
        // source(), so a lobby opened over the game is watched from the first touch's lift)
        boolean game = gameWidgetRunning() && !overlayLast;
        if (game && !lift) return;
        if (lobbyAskSeenAt < 0) {   // (the first touch: what the file holds from before is no request)
            lobbyAskSeenAt = lobbyAskFile.lastModified();
            String t = readSmall(lobbyAskFile);
            lobbyAskDone = t == null ? "" : t.trim();
        }
        lobbyAskUntil = SystemClock.uptimeMillis() + (game ? GAME_ASK_WATCH_MS : LOBBY_ASK_WATCH_MS);
        if (!lobbyAskPosted) {
            lobbyAskPosted = true;
            ui.postDelayed(lobbyAskCheck, LOBBY_ASK_STEP_MS);
        }
    }

    private void lobbyAskStep() {
        long at = lobbyAskFile.lastModified();
        if (at != lobbyAskSeenAt) {
            lobbyAskSeenAt = at;
            String t = readSmall(lobbyAskFile);
            t = t == null ? "" : t.trim();
            if (!t.isEmpty() && !t.equals(lobbyAskDone)) {
                lobbyAskDone = t;
                if (t.startsWith("keyboard ")) {
                    Log.i("touch", t.startsWith("keyboard g") ? "a game's text field tapped: Android's keyboard"
                            : "a lobby text box tapped: Android's keyboard");
                    activity.getLorieView().setKeyboardVisible(true);
                } else if (t.startsWith("voice ") && voiceChat != null) {
                    Log.i("touch", "a lobby chat box held: speak to chat");
                    voiceChat.run();
                }
            }
        }
        if (SystemClock.uptimeMillis() < lobbyAskUntil) ui.postDelayed(lobbyAskCheck, LOBBY_ASK_STEP_MS);
        else lobbyAskPosted = false;
    }

    /** @param e in the coordinates of the LorieView's parent (as Termux:X11's own listener gets it) */
    boolean onTouch(MotionEvent e) {
        int lobbyAskAction = e.getActionMasked();
        if (lobbyAskAction == MotionEvent.ACTION_DOWN || lobbyAskAction == MotionEvent.ACTION_UP)
            lobbyAskWatch(lobbyAskAction == MotionEvent.ACTION_UP);
        if (mouseHasIt(e)) return true;
        if (holdTouch(e)) return true;
        if (velocity != null) velocity.addMovement(e);
        if (dgunTouch(e)) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                finishPlacedClick();
                if (pingTapLater != null && !onPing(e.getX(), e.getY())) {   // (another touch: PING's single tap goes
                    ui.removeCallbacks(pingTapLater);   // now, its click finished just below)
                    pingTapLater.run();
                }
                finishWaitingTap();   // (before this touch moves the pointer away from the waiting tap's point)
                cancelGesture();
                // (a tap held for Area Mex's drag: this touch, near it and soon, decides it; elsewhere its click goes now)
                areaTapHeld = false;
                if (areaTapLater != null) {
                    ui.removeCallbacks(areaTapLater);
                    if (e.getEventTime() - areaTapAt <= doubleTapMs
                            && Math.hypot(e.getX() - areaTapX, e.getY() - areaTapY) <= slop * 4) areaTapHeld = true;
                    else runAreaTap();
                }
                glideStopped = gliding && Math.hypot(flingVx, flingVy) >= minFling;
                if (gliding) Log.i("touch", String.format(Locale.US, "a touch on the gliding map (%.0f px/s): %s",
                        Math.hypot(flingVx, flingVy), glideStopped ? "it stops it, no tap" : "slow, a tap as any"));
                gliding = false;
                ui.removeCallbacks(fling);   // a touch stops a gliding map
                ui.removeCallbacks(cursorOnInterface);   // (the last touch's late look: this one decides now)
                Dock dock = dock();
                // (sideways, layout A: BAR's minimap in the dock's middle takes its touches as the game does, "map")
                inDock = dock != null && inside(dock.all, toX(e.getX()), toY(e.getY()))
                        && !(dock.map != null && inside(dock.map, toX(e.getX()), toY(e.getY())));
                // (the camera knob or one of the edge rails: the camera's, the pointer left where it is; camDown)
                if (!inDock && camDown(e)) break;
                if (cursorOnDock != inDock) {   // (the pointer: hidden on the dock, back for a touch on the map)
                    cursorOnDock = inDock;
                    showCursor(cursorWanted);
                }
                // (the build options take their first tap: the menu opens with it, and the touch is the menu's; Kailil,
                // 2026-11-12, "dont require a tap first to engage ... The build menus and factory build menus should all
                // have this")
                // (and PING: held at once, or tapped twice, it must not wait for the menu)
                boolean onPingNow = inDock && dock.ping != null && inside(dock.ping, toX(e.getX()), toY(e.getY()));
                if (inDock && !dock.menu && (onPingNow
                        || insideAny(dock.live, toX(e.getX()), toY(e.getY())))) {
                    act("dock_menu");
                    dock.menu = true;
                }
                if (inDock && !dock.menu) {   // the dock in pad mode: the camera
                    padDown(e);
                    break;
                }
                ui.removeCallbacks(applyQueue);
                applyQueue.run();
                if (gridHeld && placeGone()) gridLetGo();   // (the building went some other way)
                state = State.PENDING;
                firstId = e.getPointerId(0);
                downX = curX = e.getX(); downY = curY = e.getY();
                downTime = e.getEventTime();
                // a tap before this one that waits to move a building: a second tap near it may make a double tap
                if (placeTapLater != null) {
                    ui.removeCallbacks(placeTapLater);
                    if (!nearPlaceTap(downX, downY, downTime)) runPlaceTap();
                }
                placeState();
                secondTap = nearLastTap(toX(downX), toY(downY));
                starts.clear();
                starts.put(firstId, new float[]{downX, downY});
                maxFingers = 1;
                if (velocity != null) velocity.recycle();
                velocity = VelocityTracker.obtain();
                velocity.addMovement(e);
                if (!gridHeld) moveCursor(downX, downY);   // the widget reports whether this point is on the game's interface
                if (!gridHeld && !inDock) askSnap();   // (and what lies near it, for a long press: SNAP_HOLD)
                ui.postDelayed(longPress, LONG_PRESS_MS);
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                int i = e.getActionIndex();
                starts.put(e.getPointerId(i), new float[]{e.getX(i), e.getY(i)});
                maxFingers = Math.max(maxFingers, e.getPointerCount());
                if ((state == State.LEFT_DRAG || state == State.CIRCLE) && dockSelecting) {   // a second finger on the dock:
                    // a filter for the box or circle
                    Dock d = dock();
                    float x = toX(e.getX(i)), y = toY(e.getY(i));
                    if (d != null && inside(d.all, x, y)) send(String.format(Locale.US, "docktap %.0f %.0f", x, y));
                    break;
                }
                showCursor(false);   // Kailil: the pointer flickering between two fingers looked broken
                if (state == State.PAD) {   // two fingers on the pad: pinch and twist as on the map
                    ui.removeCallbacks(padSingleTap);
                    padTapCount = 0;
                    beginTwoFinger(e, State.TWO_FINGER);
                } else if (state == State.PENDING) {
                    ui.removeCallbacks(longPress); ui.removeCallbacks(gridOnBuilding);
                    state = State.MULTI_PENDING;
                    joinedPan = false;
                    ui.postDelayed(twoHold, TWO_HOLD_MS);
                } else if (state == State.MULTI_PENDING) {
                    ui.removeCallbacks(twoHold);   // a third finger
                    ui.removeCallbacks(threeHold);
                    if (e.getPointerCount() == 3) ui.postDelayed(threeHold, THREE_HOLD_MS);
                } else if ((state == State.PAN || state == State.DRAG_WAIT) && e.getEventTime() - downTime <= JOIN_MS) {
                    // the first finger slid before the second landed: still one two-finger gesture, measured from here
                    ui.removeCallbacks(hoverTimeout);
                    state = State.MULTI_PENDING;
                    joinedPan = true;
                    for (int p = 0; p < e.getPointerCount(); p++) starts.put(e.getPointerId(p), new float[]{e.getX(p), e.getY(p)});
                } else if (state == State.PAN || state == State.DRAG_WAIT || state == State.PLACE_DRAG
                        || state == State.NUDGE || state == State.GRID_DRAG) {
                    ui.removeCallbacks(hoverTimeout);
                    beginTwoFinger(e, State.TWO_FINGER);   // a second finger joins a pan (or a building's drag): pinch/twist from here
                }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                onMove(e);
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if ((state == State.TWO_FINGER || state == State.TILT || state == State.TWO_HOLD) && e.getPointerCount() <= 2)
                    state = State.DONE;   // one finger left: stop
                break;
            case MotionEvent.ACTION_UP:
                onLastUp(e);
                break;
            case MotionEvent.ACTION_CANCEL:
                // (a tap before this touch, held back for a double tap: this one was none, so its building moves now,
                // not at some later touch)
                runPlaceTap();
                if (areaTapHeld) runAreaTap();   // (and a tap held for Area Mex's drag: its click)
                cancelGesture();
                break;
            default:
                break;
        }
        return true;
    }

    private void onMove(MotionEvent e) {
        int i = e.findPointerIndex(firstId);
        if (i >= 0) { curX = e.getX(i); curY = e.getY(i); }
        switch (state) {
            case PENDING: {
                if (i < 0 || Math.hypot(curX - downX, curY - downY) <= slop) return;
                ui.removeCallbacks(longPress); ui.removeCallbacks(gridOnBuilding);
                // speak to chat listening: a sideways swipe picks the chat's channel, the map stays (Kailil, 2026-11-06)
                if (voiceListening != null && voiceListening.getAsBoolean() && !gridHeld
                        && Math.abs(curX - downX) > 1.5f * Math.abs(curY - downY)) {
                    state = State.VOICE_SWIPE;
                    return;
                }
                if (inDock) {   // the dock in menu mode: up and down on one of its halves scroll it
                    Dock d = dock();
                    float x = toX(downX), y = toY(downY);
                    String side = d == null ? null : inside(d.left, x, y) ? "left" : inside(d.right, x, y) ? "right" : null;
                    // (the groups row, sideways: its tiles scroll when the groups and idle builders do not fit, Kailil 2026-11-11)
                    if (side == null && d != null && d.groups != null && inside(d.groups, x, y)
                            && Math.abs(curX - downX) > Math.abs(curY - downY)) side = "groups";
                    if (side != null && (side.equals("groups") || Math.abs(curY - downY) >= Math.abs(curX - downX))) {
                        state = State.DOCK_SCROLL;
                        dockSide = side;
                        padY = downY;
                        padX = downX;
                        dockScroll();
                        return;
                    }
                }
                // (one finger on the game pans, whatever the dock shows; selecting is a tap, then a drag, with the dock
                // its box or circle. Kailil, 2026-11-13: "Lets officially make one finger pan universal instead of it
                // sometimes being selection. Make selection the double tap drag ... gesture it already is": with the dock's
                // menu open and nothing picked a drag used to select)
                if (gridHeld) {   // a GRID waiting for PLACE: a drag moves its far corner further
                    state = State.GRID_DRAG;
                    moveX = downX; moveY = downY;
                    gridTo(curX, curY);
                } else if (secondTap && !inDock && place() == null) {
                    // (an area order armed: a tap, then a drag, draws its circle as a plain drag does, no selection; Kailil,
                    // 2026-11-17: "The other radial commands such as repair restore etc are working when i do the double
                    // tap drag on second press. But area mex isn't": the selection's drag swapped the dock's orders for its
                    // filters and made a box selection on release, which Area Mex did not survive)
                    if (dockArea()) {
                        startAreaDrag();
                        return;
                    }
                    // (from the game only: a dock button tapped, then a sideways drag from it, started a box selection
                    // inside the dock, its filters over the grid; dev phone 2026-11-13, BASE then a drag)
                    Dock d = dock();
                    if (d != null) {   // (the dock's selection: the corner held at its top edge, a second finger's filters)
                        dockSelecting = true;
                        act("dock_select_start");
                    }
                    if (d != null && d.circle) {
                        state = State.CIRCLE;
                        dockCircle();
                    } else startLeftDrag();
                } else decideDrag(hoverAt(downX, downY));
                return;
            }
            case DRAG_WAIT:
                decideDrag(hoverAt(downX, downY));
                return;
            case PAN:
                panTo(curX, curY);
                return;
            case PAD:
                if (i >= 0) padMove();
                return;
            case DOCK_SCROLL:
                if (i >= 0) dockScroll();
                return;
            case CIRCLE:
                if (i >= 0) dockCircle();
                return;
            case SCROLL:
                if (i >= 0) scrollTo(curY);
                return;
            case CAM:   // (the camera knob or an edge rail held: camMoveTo)
                if (i >= 0) camMoveTo(e.getEventTime());
                return;
            case LEFT_DRAG:   // (the open dock's box selection: its corner held at the dock's top, the box in sight; a
                // LINE, GRID or BORDER drag too: dragged into the dock its buildings were queued out of sight)
                if (i >= 0) moveCursor(curX, dockSelecting || shapeDragging || areaDragging ? aboveDock(curX, curY) : curY);
                return;
            case RIGHT_HOLD:   // (begun on the dock: the pointer stays with the finger, rightHoldY)
                if (i >= 0) moveCursor(curX, rightHoldY(curX, curY));
                return;
            case SNAP_HOLD:   // (a held target, moved on: the path from the finger, as without one)
                if (i < 0 || Math.hypot(curX - downX, curY - downY) <= slop * SNAP_DRAG) return;
                send("snap off");
                state = State.RIGHT_HOLD;
                press(downX, downY, InputStub.BUTTON_RIGHT, true);
                moveCursor(curX, rightHoldY(curX, curY));
                return;
            case PLACE_DRAG:
            case NUDGE:
                if (i < 0) return;
                nudgeTo(curX, curY);   // (both: the building by part of the finger's way, startPlaceDrag)
                return;
            case GRID_DRAG:
                if (i >= 0) gridTo(curX, curY);
                return;
            case MULTI_PENDING: {
                if (e.getPointerCount() < 2 || !movedPastSlop(e)) return;
                ui.removeCallbacks(twoHold);
                ui.removeCallbacks(threeHold);
                if (maxFingers >= 3) {   // three fingers: a swipe, measured from where they came down
                    state = State.THREE;
                    swipe(e);
                    return;
                }
                State kind = twoFingerKind(e);
                if (kind == null) return;
                beginTwoFinger(e, kind);
                if (kind == State.TILT) {   // the tilt counts from where the fingers came down
                    float[] sa = starts.get(idA), sb = starts.get(idB);
                    if (sa != null && sb != null) lastCy = (sa[1] + sb[1]) / 2;
                }
                return;
            }
            case TWO_HOLD:
            case THREE:
                swipe(e);
                return;
            case TWO_FINGER: {
                int a = e.findPointerIndex(idA), b = e.findPointerIndex(idB);
                if (a < 0 || b < 0) return;
                float cx = (e.getX(a) + e.getX(b)) / 2, cy = (e.getY(a) + e.getY(b)) / 2, d = dist(e, a, b);
                if (cx != lastCx || cy != lastCy) sendPan(lastCx, lastCy, cx, cy);
                if (lastDist > 0 && d > 0 && d != lastDist) {
                    if (gameWidgetRunning()) {
                        // in a game the widget zooms continuously about the pinch (wheel clicks zoomed in 12% steps)
                        send(String.format(Locale.US, "zoom %.5f %.1f %.1f", d / lastDist, toX(cx), toY(cy)));
                    } else {   // the lobby: the wheel scrolls its lists
                        zoomAcc += Math.log(d / lastDist);
                        while (zoomAcc >= ZOOM_STEP) { wheel(cx, cy, -WHEEL_CLICK); zoomAcc -= ZOOM_STEP; }   // spread
                        while (zoomAcc <= -ZOOM_STEP) { wheel(cx, cy, WHEEL_CLICK); zoomAcc += ZOOM_STEP; }   // pinch
                    }
                }
                double angle = angle(e, a, b), turn = Math.IEEEremainder(angle - lastAngle, 2 * Math.PI);
                if (rotating) {
                    send(String.format(Locale.US, "rot %.4f", turn));
                } else if (Math.abs(rotateAcc += turn) >= ROTATE_START) {
                    rotating = true;   // the whole twist so far, so the map stays under the fingers
                    send(String.format(Locale.US, "rot %.4f", rotateAcc));
                }
                lastCx = cx; lastCy = cy; lastDist = d; lastAngle = angle;
                return;
            }
            case TILT: {
                int a = e.findPointerIndex(idA), b = e.findPointerIndex(idB);
                if (a < 0 || b < 0) return;
                float cy = (e.getY(a) + e.getY(b)) / 2;
                float h = view().getInputSourceRect().height();
                if (cy != lastCy && h > 0)
                    send(String.format(Locale.US, "tilt %.4f", (toY(cy) - toY(lastCy)) / h));   // fraction of the screen height
                lastCy = cy;
                return;
            }
            default:
        }
    }

    private void onLastUp(MotionEvent e) {
        ui.removeCallbacks(longPress); ui.removeCallbacks(gridOnBuilding);
        ui.removeCallbacks(hoverTimeout);
        ui.removeCallbacks(twoHold);
        ui.removeCallbacks(threeHold);
        // (the drawing finger's own last point: when it lifted first, a box, a circle or a path ended at the other
        // finger, a dock filter held by it; release overhaul audit, 2026-11-21)
        int first = e.findPointerIndex(firstId);
        if (first >= 0) { curX = e.getX(first); curY = e.getY(first); }
        if (state != State.PENDING) runPlaceTap();   // (not a double tap: the tap before moves its building now)
        if (areaTapHeld) runAreaTap();   // (this touch drew no circle: the held tap's click first)
        boolean flicked = false;   // (a quick scroll: the wheel turned where the finger came down, the pointer there)
        switch (state) {
            case PENDING:
                if (glideStopped) break;   // (a tap that stopped the gliding map only stops it)
                if (onPing(downX, downY)) pingTap(downX, downY);
                else tap(downX, downY);
                break;
            case DRAG_WAIT:
                int quick = hoverAt(downX, downY);
                if (quick == HOVER_SCROLL && Math.abs(curY - downY) >= Math.abs(curX - downX)) {
                    scrollY = downY;   // a quick flick in one of BAR's windows: it scrolls as a slower drag does
                    scrollTo(curY);
                    flicked = true;
                } else if (quick == HOVER_INTERFACE || quick == HOVER_SCROLL) {   // a quick drag on the interface
                    press(downX, downY, InputStub.BUTTON_LEFT, true);
                    press(curX, curY, InputStub.BUTTON_LEFT, false);
                } else if (startPlaceDrag()) {   // (ONE picked: the building moved, the map stays)
                } else {
                    startPan();
                    flingIfFast();
                }
                break;
            case PAN:
                panTo(curX, curY);
                flingIfFast();
                break;
            case CAM: {
                // (a touch on the knob or a rail that lifts without moving, before a long press's time: a tap on the map
                // under it. The touch playtest's converter taps hit the knob and did nothing, NB3-4; RC 0.2.0 item 4)
                boolean still = camMove == PadMove.NONE && Math.hypot(curX - downX, curY - downY) <= CAM_TAP_PX
                        && e.getEventTime() - downTime < LONG_PRESS_MS;
                camUp();
                if (still) {
                    send("camtap");   // (tools: camctl-phone-test)
                    tap(downX, downY);
                }
                break;
            }
            case LEFT_DRAG:
                press(curX, dockSelecting || shapeDragging || areaDragging ? aboveDock(curX, curY) : curY,
                        InputStub.BUTTON_LEFT, false);
                releaseKeys();
                endDockSelect();
                shapeDragging = false;
                areaDragging = false;
                break;
            case PAD:
                padUp(e);
                break;
            case CIRCLE:   // let go: the widget picks what the circle holds (dock_select_end)
                dockCircle();
                endDockSelect();
                break;
            case DOCK_SCROLL: {   // let go: its speed, for the widget's settle (a quick flick: the next rows)
                float vy = 0, vx = 0;
                if (velocity != null) {
                    velocity.computeCurrentVelocity(1000);
                    vy = velocity.getYVelocity(firstId);
                    vx = velocity.getXVelocity(firstId);
                }
                // (and sideways: the groups row settles on whole tiles too)
                send(String.format(Locale.US, "dockfling %s %.1f %.1f", dockSide, vy * yPerViewPixel(),
                        vx * xPerViewPixel()));
                break;
            }
            case RIGHT_HOLD:
                press(curX, rightHoldY(curX, curY), InputStub.BUTTON_RIGHT, false);
                break;
            case SNAP_HOLD:
                giveSnap();
                break;
            case VOICE_SWIPE:
                if (Math.abs(curX - downX) >= 3 * slop) act(curX > downX ? "voice_channel_next" : "voice_channel_prev");
                break;
            case MULTI_PENDING:
                if (!joinedPan && e.getEventTime() - downTime <= MULTI_TAP_MS) {
                    if (maxFingers == 2) {
                        press(downX, downY, InputStub.BUTTON_RIGHT, true);
                        press(downX, downY, InputStub.BUTTON_RIGHT, false);
                    } else if (maxFingers == 3) {   // a tap speaks to chat (VoiceChat); two quick ones the keyboard
                        long t = e.getEventTime();
                        if (threeTapAt >= 0 && t - threeTapAt <= THREE_DOUBLE_MS) {
                            ui.removeCallbacks(threeTapVoice);
                            threeTapAt = -1;
                            activity.toggleKeyboardVisibility();
                        } else {
                            threeTapAt = t;
                            ui.removeCallbacks(threeTapVoice);
                            if (voiceChat != null) ui.postDelayed(threeTapVoice, THREE_DOUBLE_MS);
                        }
                    }
                }
                break;
            default:
        }
        // (where the finger let go: on the dock the pointer rests hidden, showCursor; the camera pad is on the dock and
        // keeps no curX of its own)
        // (a pan leaves the pointer where the finger came down, the camera moved under it: it is looked at there, not
        // where the finger let go; a pan from the replay's speed column left the arrow over its buttons, the look at the
        // lift's place never answered, dev phone sideways 2026-11-19. A scroll in one of BAR's windows too: its wheel
        // turns at the down point, and the arrow stayed over the Settings list after a drag through it, the same day)
        boolean atDown = state == State.PAN || state == State.SCROLL || flicked;
        float lookX = atDown ? downX : curX, lookY = atDown ? downY : curY;
        Dock endDock = dock();
        cursorOnDock = state == State.PAD || state == State.CAM || endDock != null && inside(endDock.all, toX(lookX), toY(lookY))
                && !(endDock.map != null && inside(endDock.map, toX(lookX), toY(lookY)));
        // (and on BAR's own interface, its windows and panels by the game widget's fresh answer: the arrow stood where
        // the last tap was, over Settings' tabs and switches and on the top bar, dev phone screenshots 2026-11-18; on the
        // map it shows, BAR's command cursor)
        if (!cursorOnDock && System.currentTimeMillis() - hoverFile.lastModified() <= HOVER_STALE_MS) {
            int h = hoverAt(lookX, lookY);
            if (h == HOVER_INTERFACE || h == HOVER_SCROLL || h == HOVER_TAP) cursorOnDock = true;
            else if (h == HOVER_UNKNOWN) {   // (the widget answers for the pointer's new place a frame or so later)
                upX = lookX; upY = lookY; upLooks = 0;
                ui.postDelayed(cursorOnInterface, CURSOR_LOOK_MS);
            }
        }
        state = State.IDLE;
        showCursor(true);
        if (velocity != null) { velocity.recycle(); velocity = null; }
        ui.postDelayed(applyQueue, QUEUE_LOOK_MS);   // (a tap on QUEUE: the game has it by then)
        ui.removeCallbacks(restartLater);
        ui.postDelayed(restartLater, LOG_RESTART_DELAY_MS);   // between gestures only
    }

    // The touch log begun anew a moment after a lift, if no finger is down by then: at once, the lift's own lines went
    // before the widgets' next frame read them (a CIRCLE that never selected, the knob left lit; release overhaul audit,
    // 2026-11-21).
    private static final long LOG_RESTART_DELAY_MS = 500;
    private final Runnable restartLater = this::restartLogIfIdle;
    private void restartLogIfIdle() {
        if (state == State.IDLE) io.post(() -> { if (logBytes > LOG_RESTART_BYTES) restartLog(); });
    }

    private void cancelGesture() {
        ui.removeCallbacks(longPress); ui.removeCallbacks(gridOnBuilding);
        ui.removeCallbacks(hoverTimeout);
        ui.removeCallbacks(twoHold);
        ui.removeCallbacks(threeHold);
        boolean shapeCancelled = state == State.LEFT_DRAG && shapeDragging;
        boolean area = areaDragging;
        shapeDragging = false;
        areaDragging = false;
        if (shapeCancelled) {
            // (a LINE, GRID or BORDER drag the system took back, a palm or the screen going off: the building put away, then
            // the button up with its keys; let go at once it queued one at the drag's start, review 2026-11-15)
            final float x = downX, y = downY;
            releaseAfterCancel(() -> { press(x, y, InputStub.BUTTON_LEFT, false); if (!gridHeld) releaseKeys(); });
        } else if (state == State.LEFT_DRAG) {
            // (let go where the finger was, as a lift does: at the drag's start a box was a click there, the selection
            // cleared, Area Mex's circle had no radius and a path's order went back to its start; release overhaul audit,
            // 2026-11-21)
            press(curX, dockSelecting || area ? aboveDock(curX, curY) : curY, InputStub.BUTTON_LEFT, false);
        }
        if (state == State.RIGHT_HOLD) press(curX, rightHoldY(curX, curY), InputStub.BUTTON_RIGHT, false);
        if (state == State.SNAP_HOLD) send("snap off");   // (taken back before the lift: no order)
        // (a dock scroll the system took back, its PiP or edge gesture monitors: let go at rest, or the widget's rows stayed
        // between two rows until the next touch; dev phone 2026-11-17, the split dock sideways after an upward flick)
        if (state == State.DOCK_SCROLL) send("dockfling " + dockSide + " 0.0 0.0");
        if (state == State.CAM) camUp();   // (the knob or rail let go of: no longer lit)
        endDockSelect();
        if (!gridHeld && !shapeCancelled) releaseKeys();
        state = State.IDLE;
        showCursor(true);
    }

    // ---- the camera knob and edge rails ----------------------------------------------------------------------------

    /** bardroid_camctl.txt as bardroid_camctl.lua last wrote it, read at most every 100 ms; nothing in an old file. */
    private void readCam() {
        long now = SystemClock.uptimeMillis();
        if (now - camReadAt < 100) return;
        camReadAt = now;
        long mod = camFile.lastModified();
        if (mod == 0 || System.currentTimeMillis() - mod > HOVER_STALE_MS || !gameWidgetRunning()) {
            camKnob = camZoom = camTurn = null;
            camModified = 0;
            return;
        }
        if (mod == camModified) return;
        camModified = mod;
        float[] k = null, z = null, t = null;
        float gain = 1f;
        String text = readSmall(camFile);
        if (text != null) {
            for (String line : text.split("\n")) {
                String[] f = line.trim().split(" ");
                if (f.length == 2 && f[0].equals("gain")) {
                    try { gain = Math.max(0.25f, Math.min(3f, Float.parseFloat(f[1]))); } catch (NumberFormatException ignored) {}
                    continue;
                }
                if (f.length != 5) continue;
                try {
                    float[] r = {Float.parseFloat(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3]), Float.parseFloat(f[4])};
                    if (f[0].equals("knob")) k = r;
                    else if (f[0].equals("zoom")) z = r;
                    else if (f[0].equals("turn")) t = r;
                } catch (NumberFormatException ignored) {}
            }
        }
        camKnob = k;
        camZoom = z;
        camTurn = t;
        camGain = gain;
    }

    // Android's back gesture under gesture navigation (the Fold7: navigation_mode 2) starts at the screen's sides, where
    // the zoom rail lies (the right edge, the left one left-handed): a finger that set off sideways on it went to
    // Android's Back, the game's Escape. The knob and the rails are kept out of that gesture while they show (the view's
    // system gesture exclusion, asked again by GameActivity every 500 ms); three-button navigation has no such gesture.
    private final java.util.ArrayList<Rect> camExcluded = new java.util.ArrayList<>();

    void updateGestureExclusion() {
        if (android.os.Build.VERSION.SDK_INT < 29) return;
        readCam();
        java.util.ArrayList<Rect> want = new java.util.ArrayList<>();
        RectF src = view().getInputSourceRect();
        for (float[] r : new float[][] {camKnob, camZoom, camTurn}) {
            if (r == null) continue;
            Rect v = fromXRect(r);
            // (a rail along the X screen's side out to the view's: the picture can stop a pixel or two short of the
            // display's edge, where the gesture starts)
            if (r[0] <= src.left + 1) v.left = Math.min(v.left, 0);
            if (r[2] >= src.right - 1) v.right = Math.max(v.right, view().getWidth());
            want.add(v);
        }
        if (want.equals(camExcluded)) return;
        camExcluded.clear();
        camExcluded.addAll(want);
        view().setSystemGestureExclusionRects(want);
        Log.i("touch", want.isEmpty() ? "camera controls gone: the back gesture's edges as Android has them"
                : "camera controls kept from the back gesture: " + want);
    }

    /** An X screen rect in the view's own pixels, rounded outwards. */
    private Rect fromXRect(float[] r) {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        RectF src = v.getInputSourceRect();
        if (src.width() <= 0 || src.height() <= 0 || vp.width() <= 0)
            return new Rect((int) r[0], (int) r[1], (int) Math.ceil(r[2]), (int) Math.ceil(r[3]));
        float sx = vp.width() / src.width(), sy = vp.height() / src.height();
        return new Rect((int) Math.floor((r[0] - src.left) * sx + vp.left), (int) Math.floor((r[1] - src.top) * sy + vp.top),
                (int) Math.ceil((r[2] - src.left) * sx + vp.left), (int) Math.ceil((r[3] - src.top) * sy + vp.top));
    }

    /**
     * How much of a step to make: its share of a second's way at the finger's speed (smoothed over the last steps), so a
     * slow drag makes fine steps and a fast one large ones; the Settings' sensitivity on top.
     */
    private float camStepGain(float stepPx, long t) {
        float h = Math.max(1, view().getHeight());
        long dt = Math.max(4, t - camT);
        float v = Math.abs(stepPx) / h / (dt / 1000f);   // screen heights a second
        camSpeed = camSpeed <= 0 ? v : camSpeed * 0.55f + v * 0.45f;
        camT = t;
        // (the zoom rail never under the dock pad's own gain: three slow full-length drags zoomed out a fifth, "the rail
        // is broken"; the touch playtest NB2-5, RC 0.2.0 item 4. Fast drags still go further, the sensitivity on top)
        float min = camKind == CAM_ZOOM ? CAM_ZOOM_GAIN_MIN : CAM_GAIN_MIN;
        return Math.max(min, Math.min(CAM_GAIN_MAX, camSpeed / CAM_SPEED_REF)) * camGain;
    }

    /** A touch on the camera knob (its circle) or a rail: the camera's until it lifts (CAM). False: on neither. */
    private boolean camDown(MotionEvent e) {
        readCam();
        float x = toX(e.getX()), y = toY(e.getY());
        int kind = -1;
        if (camKnob != null) {
            float cx = (camKnob[0] + camKnob[2]) / 2, cy = (camKnob[1] + camKnob[3]) / 2, r = (camKnob[2] - camKnob[0]) / 2;
            // (a little past its edge too: a thumb lands off the middle)
            if (Math.hypot(x - cx, y - cy) <= r * 1.15f) kind = CAM_KNOB;
        }
        if (kind < 0 && camZoom != null && inside(camZoom, x, y)) kind = CAM_ZOOM;
        if (kind < 0 && camTurn != null && inside(camTurn, x, y)) kind = CAM_TURN;
        if (kind < 0) return false;
        state = State.CAM;
        camKind = kind;
        camMove = PadMove.NONE;
        firstId = e.getPointerId(0);
        downX = curX = camX = e.getX();
        downY = curY = camY = e.getY();
        downTime = e.getEventTime();
        starts.clear();
        starts.put(firstId, new float[]{downX, downY});
        maxFingers = 1;
        if (velocity != null) { velocity.recycle(); velocity = null; }
        cursorOnDock = true;   // (the pointer stays where it was, hidden, as on the dock)
        showCursor(cursorWanted);
        send("camheld " + (kind == CAM_KNOB ? "knob" : kind == CAM_ZOOM ? "zoom" : "turn"));
        return true;
    }

    /**
     * The finger on the knob or a rail moved: the knob's first slide decides (up or down zooms, sideways turns, the dock
     * pad's dead zones), a rail its own way once past the slop; then the dock pad's lines, down closer, as it.
     */
    private void camMoveTo(long t) {
        float dx = curX - downX, dy = curY - downY, ax = Math.abs(dx), ay = Math.abs(dy);
        if (camMove == PadMove.NONE) {
            if (camKind == CAM_KNOB) {
                if (ay > slop && ay >= ax) camMove = PadMove.ZOOM;
                else if (ax > PAD_ROTATE_DEAD * slop && ax > 1.5f * ay) camMove = PadMove.ROTATE;
                else return;
            } else {
                if (Math.hypot(dx, dy) <= slop) return;
                camMove = camKind == CAM_ZOOM ? PadMove.ZOOM : PadMove.ROTATE;
            }
            camX = curX;
            camY = curY;
            camT = t;
            camSpeed = 0;
            return;
        }
        float[] c = worldCentre();
        if (camMove == PadMove.ZOOM) {
            float h = view().getHeight();
            if (h > 0 && curY != camY) {
                float step = curY - camY;
                send(String.format(Locale.US, "zoom %.5f %.1f %.1f",
                        Math.exp(step / h * PAD_ZOOM_PER_SCREEN * camStepGain(step, t)), toX(c[0]), toY(c[1])));
            }
        } else if (camMove == PadMove.ROTATE) {
            float w = view().getWidth();
            if (w > 0 && curX != camX) {
                float step = curX - camX;
                // (the turn rail the other way from the knob's sideways slide: Kailil, 2026-11-19, "swap the horizontal
                // slider direction. invert it. the slider that is under the joystick to rotate the camera")
                float way = camKind == CAM_TURN ? -1f : 1f;
                send(String.format(Locale.US, "rot %.4f", way * step / w * PAD_ROTATE_PER_WIDTH * camStepGain(step, t)));
            }
        }
        camX = curX;
        camY = curY;
    }

    /** The finger left the knob or rail (or the system took the touch back): no longer lit. */
    private void camUp() {
        send("camheld none");
        camKind = -1;
        camMove = PadMove.NONE;
    }

    // ---- the portrait dock ----------------------------------------------------------------------------------------

    /**
     * The dock as bardroid_portrait.lua last wrote it ("dock x0 y0 x1 y1 pad|menu", "left ...", "right ...", X screen
     * pixels; "dock none" when it is down), read at most every 100 ms; null: no dock, no game, or an old file.
     */
    private Dock dock() {
        long now = SystemClock.uptimeMillis();
        if (now - dockReadAt < 100) return dockCache;
        dockReadAt = now;
        long mod = dockFile.lastModified();
        if (mod == 0 || System.currentTimeMillis() - mod > HOVER_STALE_MS || !gameWidgetRunning()) {
            dockCache = null;
            return null;
        }
        if (mod == dockModified) return dockCache;
        dockModified = mod;
        String text = readSmall(dockFile);
        Dock d = null;
        if (text != null) {
            try {
                for (String line : text.split("\n")) {
                    String[] f = line.trim().split(" ");
                    if (d != null && f.length == 4 && (f[0].equals("stickl") || f[0].equals("stickr"))) {
                        float[] c = {Float.parseFloat(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3])};
                        if (f[0].equals("stickl")) d.stickL = c; else d.stickR = c;
                        continue;
                    }
                    if (d != null && f.length == 2 && f[0].equals("back")) { d.back = f[1]; continue; }
                    if (f.length < 5) continue;   // (the "select box|circle" line: below)
                    float[] r = {Float.parseFloat(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3]), Float.parseFloat(f[4])};
                    if (f[0].equals("dock") && f.length == 6) {
                        d = new Dock();
                        d.all = r;
                        d.menu = f[5].equals("menu");
                    } else if (d != null && f[0].equals("left")) d.left = r;
                    else if (d != null && f[0].equals("right")) d.right = r;
                    else if (d != null && f[0].equals("groups")) d.groups = r;
                    else if (d != null && f[0].equals("map")) d.map = r;
                    else if (d != null && f[0].equals("gap")) d.gap = r;
                    else if (d != null && f[0].equals("live")) d.live.add(r);
                    else if (d != null && f[0].equals("ping")) d.ping = r;
                    else if (d != null && f[0].equals("fire")) d.fire = r;
                    else if (d != null && f[0].equals("fire2")) d.fire2 = r;
                    else if (d != null && f[0].equals("cancel")) d.cancel = r;
                }
                if (d != null) {
                    d.circle = text.contains("\nselect circle");
                    d.draw = text.contains("\ndraw 1");
                    d.areaOnly = text.contains("\ndraw 3");
                    d.area = d.areaOnly || text.contains("\ndraw 2");
                    d.dgun = text.contains("\ndgun 1") && d.stickL != null && d.stickR != null && d.fire != null
                            && d.cancel != null;
                    d.dgunAuto = text.contains("\ndgunauto 1");
                }
            } catch (NumberFormatException e) { d = null; }
        }
        if (d != null && (d.left == null || d.right == null)) d = null;
        dockCache = d;
        return d;
    }

    private boolean dockDraw() {
        Dock d = dock();
        return d != null && d.draw;
    }

    private boolean dockArea() {
        Dock d = dock();
        return d != null && d.area;
    }

    /**
     * An area order armed (Area Mex, Reclaim, Repair...): a drag on the game is BAR's left drag, which draws the order's
     * circle from where the finger came down (Kailil, 2026-11-17: "Area mex command is not working anymore. I cant draw
     * the vanilla circle thing to expand it"; the drag had panned). Its edge held at the dock's top, as a path's.
     */
    private void startAreaDrag() {
        if (areaTapHeld) {   // (the tap just before: this drag is what it waited for, its click dropped)
            areaTapLater = null;
            areaTapHeld = false;
        }
        startLeftDrag();
        areaDragging = true;
    }

    private boolean dockAreaOnly() {
        Dock d = dock();
        return d != null && d.areaOnly;
    }

    /**
     * A tap on the map with an area-only order armed (Area Mex): its click waits for doubleTapMs, as a tap, then a drag,
     * draws the circle (Kailil, 2026-11-17: tap then drag drew Repair's and Restore's circles but not Area Mex's: the tap's
     * click gave Area Mex at a point, nothing there, and the order was used up before the drag). No second touch: the
     * click as before; a second touch that draws the circle drops it (startAreaDrag); any other, it goes first.
     */
    private void holdAreaTap(float vx, float vy) {
        areaTapX = vx;
        areaTapY = vy;
        areaTapAt = SystemClock.uptimeMillis();
        areaTapLater = () -> {
            areaTapLater = null;
            areaTapHeld = false;
            clickWhenSeen(vx, vy, HOVER_ASKS);
        };
        ui.postDelayed(areaTapLater, doubleTapMs);
    }

    /** The held tap's click now (its touch did not draw the circle). */
    private void runAreaTap() {
        Runnable r = areaTapLater;
        areaTapLater = null;
        areaTapHeld = false;
        if (r != null) {
            ui.removeCallbacks(r);
            r.run();
        }
    }

    /** A drag on the game with units to order: BAR's right drag from where the finger came down (dockDraw). */
    private void startRightDrag() {
        state = State.RIGHT_HOLD;
        press(downX, downY, InputStub.BUTTON_RIGHT, true);
        moveCursor(curX, curY);
    }

    private void padDown(MotionEvent e) {
        state = State.PAD;
        firstId = e.getPointerId(0);
        downX = curX = padX = e.getX();
        downY = curY = padY = e.getY();
        downTime = e.getEventTime();
        ui.removeCallbacks(padSingleTap);
        boolean near = padTapX >= 0 && Math.hypot(downX - padTapX, downY - padTapY) <= slop * 8;
        padTaps = near && downTime - padTapUpAt <= doubleTapMs ? padTapCount : 0;
        padMove = PadMove.NONE;
        starts.clear();
        starts.put(firstId, new float[]{downX, downY});
        maxFingers = 1;
        if (velocity != null) velocity.recycle();
        velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
    }

    /** The camera from a finger on the pad: which move is decided once, by the taps before it and its first slide. */
    private void padMove() {
        float dx = curX - downX, dy = curY - downY, ax = Math.abs(dx), ay = Math.abs(dy);
        if (padMove == PadMove.NONE) {
            if (padTaps == 0) {
                if (Math.hypot(dx, dy) <= slop) return;
                padMove = PadMove.PAN;
                padX = downX;
                padY = downY;
            } else if (padTaps == 1) {
                if (ay > slop && ay >= ax) padMove = PadMove.ZOOM;
                else if (ax > PAD_ROTATE_DEAD * slop && ax > 1.5f * ay) padMove = PadMove.ROTATE;
                else return;
                padX = curX;
                padY = curY;
                return;
            } else {
                if (!(ay > slop && ay >= ax)) return;   // (sideways after three taps: nothing yet)
                padMove = PadMove.TILT;
                padX = curX;
                padY = curY;
                return;
            }
        }
        float[] c = worldCentre();
        switch (padMove) {
            case PAN:
                sendPan(c[0], c[1], c[0] + (curX - padX) * PAD_PAN_GAIN, c[1] + (curY - padY) * PAD_PAN_GAIN);
                break;
            case ZOOM: {   // down: closer, up: farther (Kailil, 2026-11-09: "reverse the direction ... invert it")
                float h = view().getHeight();
                if (h > 0) send(String.format(Locale.US, "zoom %.5f %.1f %.1f",
                        Math.exp((curY - padY) / h * PAD_ZOOM_PER_SCREEN), toX(c[0]), toY(c[1])));
                break;
            }
            case ROTATE: {
                float w = view().getWidth();
                if (w > 0) send(String.format(Locale.US, "rot %.4f", (curX - padX) / w * PAD_ROTATE_PER_WIDTH));
                break;
            }
            case TILT: {
                float h = view().getInputSourceRect().height();
                if (h > 0) send(String.format(Locale.US, "tilt %.4f", (toY(curY) - toY(padY)) / h));
                break;
            }
            default:
        }
        padX = curX;
        padY = curY;
    }

    /** A finger let go on the pad: a lone quick tap opens the dock's menu once no second tap follows; a pan glides. */
    private void padUp(MotionEvent e) {
        if (padMove == PadMove.NONE && glideStopped) {   // (a tap that stopped the gliding camera only stops it)
            padTapCount = 0;
            return;
        }
        if (padMove == PadMove.NONE && e.getEventTime() - downTime <= MULTI_TAP_MS) {
            padTapCount = padTaps + 1;
            padTapUpAt = e.getEventTime();
            padTapX = downX;
            padTapY = downY;
            if (padTapCount == 1) ui.postDelayed(padSingleTap, doubleTapMs);
            return;
        }
        padTapCount = 0;
        if (padMove != PadMove.PAN || velocity == null) return;
        velocity.computeCurrentVelocity(1000);
        float vx = velocity.getXVelocity(firstId), vy = velocity.getYVelocity(firstId);
        if (Math.hypot(vx, vy) < minFling) return;
        float[] c = worldCentre();
        flingX = c[0];
        flingY = c[1];
        flingVx = vx * PAD_PAN_GAIN;
        flingVy = vy * PAD_PAN_GAIN;
        gliding = true;
        ui.postDelayed(fling, FLING_FRAME_MS);
    }

    /** The middle of the game above the dock, view pixels (the pad pans and zooms about it). */
    private float[] worldCentre() {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        RectF src = v.getInputSourceRect();
        float top = v.getTop() + vp.top;
        Dock d = dock();
        float dockTop = d != null ? d.all[1] : src.bottom;
        float bottom = top + (dockTop - src.top) * vp.height() / Math.max(1f, src.height());
        return new float[]{v.getLeft() + vp.exactCenterX(), (top + bottom) / 2};
    }

    private void dockScroll() {   // (and sideways: a half with nothing to scroll pans the camera, bardroid_portrait.lua)
        if (curY == padY && curX == padX) return;
        send(String.format(Locale.US, "dockscroll %s %.1f %.1f", dockSide, toY(curY) - toY(padY), toX(curX) - toX(padX)));
        padY = curY;
        padX = curX;
    }

    /** The circle selection: its middle where the finger came down, its edge at the finger (X screen pixels). */
    private void dockCircle() {
        float cx = toX(downX), cy = toY(downY);
        float r = (float) Math.hypot(toX(curX) - cx, toY(curY) - cy);
        send(String.format(Locale.US, "dockcircle %.0f %.0f %.0f", cx, cy, r));
    }

    private void endDockSelect() {
        if (!dockSelecting) return;
        dockSelecting = false;
        act("dock_select_end");
    }

    private float yPerViewPixel() {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        return vp.height() > 0 ? v.getInputSourceRect().height() / vp.height() : 1;
    }

    /**
     * The X pointer is hidden while two or more fingers are down, in first person (its own crosshair), and in the lobby
     * while fingers play it (an arrow left where the last tap was, on a touch screen: dev phone screenshots,
     * 2026-11-10); a mouse, keyboard or the pad brings it back at once (source), a game shows it again as before. In a
     * game a finger's touch that ended on the dock leaves it hidden until a finger comes down off the dock (the arrow
     * lay on the dock's buttons where the last tap was, over Fight: dev phone 2026-11-12), and so does one that ended on
     * BAR's own windows and panels (Settings, the top bar: 2026-11-18); on the map it shows, BAR's command cursor. The X server keeps a hidden pointer hidden through the taps' mouse events (patch 0014); the first
     * call of this screen sets it either way (a hidden one from an earlier screen stays hidden there otherwise).
     */
    // A touch that ended where the game's widget had not answered yet: looked at again a few times, the pointer hidden
    // if it was BAR's interface (a new touch cancels it). At the lift the answer was still the old place's nearly always
    // (Settings' tabs, dev phone 2026-11-18).
    private static final long CURSOR_LOOK_MS = 150;
    private static final int CURSOR_LOOKS = 5;
    private float upX, upY;
    private int upLooks;
    private final Runnable cursorOnInterface = new Runnable() {
        @Override public void run() {
            if (state != State.IDLE || cursorOnDock) return;
            int h = hoverAt(upX, upY);
            if (h == HOVER_INTERFACE || h == HOVER_SCROLL || h == HOVER_TAP) {
                cursorOnDock = true;
                showCursor(cursorWanted);
            } else if (h == HOVER_UNKNOWN && ++upLooks < CURSOR_LOOKS) {
                ui.postDelayed(this, CURSOR_LOOK_MS);
            }
        }
    };

    private void showCursor(boolean visible) {
        cursorWanted = visible;
        visible &= !firstPerson && !(fingersLast && (!gameWidgetRunning() || cursorOnDock || overlayLast));
        if (cursorSynced && cursorHidden == !visible) return;
        cursorSynced = true;
        cursorHidden = !visible;
        view().setCursorVisible(visible);
    }

    /** A one-finger drag: a left drag where it started on the game's interface, else a pan; not known yet: wait. */
    private void decideDrag(int hover) {
        if (hover == HOVER_UNKNOWN) {
            if (state != State.DRAG_WAIT) {
                state = State.DRAG_WAIT;
                ui.postDelayed(hoverTimeout, HOVER_WAIT_MS);
            }
            return;
        }
        ui.removeCallbacks(hoverTimeout);
        if (hover == HOVER_MAP && (startShapeDrag() || startPlaceDrag())) return;
        if (hover == HOVER_MAP && !gridHeld && place() == null && dockDraw()) { startRightDrag(); return; }
        if (hover == HOVER_MAP && !gridHeld && place() == null && dockArea()) { startAreaDrag(); return; }
        if (hover == HOVER_SCROLL && Math.abs(curY - downY) >= Math.abs(curX - downX)) startScroll();
        else if (hover == HOVER_INTERFACE || hover == HOVER_SCROLL) startLeftDrag();   // (a window's sliders: sideways)
        else startPan();
    }

    /**
     * A vertical drag in one of BAR's windows (Settings, key bindings, ...): the mouse wheel at where it started, one
     * step per SCROLL_STEP of the view's height the finger moves; the content follows the finger.
     */
    private void startScroll() {
        state = State.SCROLL;
        scrollY = downY;
        scrollTo(curY);
    }

    private void scrollTo(float y) {
        float step = Math.max(1, view().getHeight() * SCROLL_STEP);
        while (y - scrollY >= step) { wheel(downX, downY, -WHEEL_CLICK); scrollY += step; }   // finger down: back up
        while (scrollY - y >= step) { wheel(downX, downY, WHEEL_CLICK); scrollY -= step; }    // finger up: further down
    }

    /**
     * ONE picked: a drag on the map moves the building instead of the map. With none waiting it follows the finger;
     * with one waiting (placed earlier, not by a tap just now) the drag nudges it, from on it too. A GRID only from a
     * long press that never moved (longPress): a drag from the building made one, and so did a finger resting after a
     * drag, and both caught fine placing (Kailil, 2026-11-12: "Grid mode should only activate with my long press if my
     * finger doesn't move at all"). False: not ONE.
     */
    private boolean startPlaceDrag() {
        if (!placingOne) return false;
        runPlaceTap();
        // (none waiting: the building where the finger came down, then moved as a waiting one is, finely at first; it
        // followed the finger 1:1, too quick to place exactly, Kailil 2026-11-11)
        if (waitingAtDown) {
            state = State.NUDGE;
        } else {
            state = State.PLACE_DRAG;
            sendSpot(downX, downY);
        }
        moveX = downX; moveY = downY;
        nudgeFromX = downX; nudgeFromY = downY;
        // (the X pointer goes with the building: BAR's own ghost, red where it cannot stand, is drawn at the pointer,
        // and it stayed where the finger came down, a second building beside the moved one; dev phone, 2026-11-11)
        float[] spot = spotNow(place());   // (a tap's move just sent: from there, not the place file's older spot)
        boolean fromSpot = waitingAtDown && spot != null;
        ptrX = fromSpot ? spot[0] : toX(downX);
        ptrY = fromSpot ? spot[1] : toY(aboveDock(downX, downY));
        nudgeTo(curX, curY);
        return true;
    }

    /**
     * The building waiting (or the one under a finger held still where it came down) becomes the first corner of a
     * GRID, on the controller's system (Kailil, 2026-10-30): BAR's own build drag with Shift+Alt, so the engine draws
     * its transparent buildings and places them all. The left button goes down there and stays down: the finger's way
     * moves the far corner, a later drag moves it further, and PLACE or a double tap lets go (a burst of press and release
     * placed only the last building: the engine reads the modifier keys once a frame). A buzz as for the three-finger
     * gestures, "GRID" over it (bardroid_buildmenu.lua).
     */
    private void startGrid() { startGrid("grid"); }

    /** The building picked with LINE, GRID or BORDER: that shape's name; null with ONE or none. */
    private String shapePicked() {
        Place p = place();
        String s = p == null ? null : p.shape;
        return s == null || s.equals("one") ? null : s;
    }

    /** As startGrid, BAR's build drag held as the shape given: "grid", "line" or "border". */
    private void startGrid(String shape) {
        runPlaceTap();
        float[] spot = spotNow(place());   // (a tap's move just sent: from there, not the place file's older spot)
        boolean atFinger = state == State.PENDING && !waitingAtDown;
        // (a building being dragged: from the pointer, which moved with it; the place file's spot can be a write behind)
        boolean dragged = state == State.PLACE_DRAG || state == State.NUDGE;
        gridX = dragged ? ptrX : atFinger || spot == null ? toX(curX) : spot[0];
        gridY = dragged ? ptrY : atFinger || spot == null ? toY(curY) : spot[1];
        gridStartX = gridX; gridStartY = gridY;
        send(String.format(Locale.US, "grid held %.0f %.0f", gridStartX, gridStartY));   // (its first corner: ground now)
        if (!"grid".equals(shape)) send("grid shape " + shape);   // (the dock lights LINE or BORDER, not GRID)
        send("spot none");
        spotSentAt = -1;
        sentSpot = null;
        state = State.GRID_DRAG;
        shapeKeys(shape);
        LorieView v = view();
        v.sendMouseEvent(gridX, gridY, InputStub.BUTTON_UNDEFINED, false, false);
        v.sendMouseEvent(gridX, gridY, InputStub.BUTTON_LEFT, true, false);
        gridHeld = true;
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** The left button up where the far corner is (the grid placed), the keys a moment later: the engine reads them then. */
    private void gridPlace() {
        if (!gridHeld) return;
        gridHeld = false;
        view().sendMouseEvent(gridX, gridY, InputStub.BUTTON_LEFT, false, false);
        ui.postDelayed(keysUp, GRID_KEYS_MS);
        send("grid free");
    }

    /** The keys up, a moment after the click they go with. */
    private final Runnable keysUp = () -> { if (!gridHeld) releaseKeys(); };

    /** The building put away first, then the button let go: nothing is placed. */
    private void gridCancel() {
        releaseAfterCancel(this::gridPlace);
    }

    /**
     * Whether the building is put away for certain: the game's place file fresh and naming none, or no game. A stale
     * file (the game screen away: the engine does not draw, so does not write it) is not "none": a GRID held over it
     * was let go with Shift+Alt down and built (review 2026-11-15).
     */
    private boolean placeGone() {
        if (!gameWidgetRunning()) return true;
        return System.currentTimeMillis() - placeFile.lastModified() <= HOVER_STALE_MS && place() == null;
    }

    /**
     * The building put away ("act cancel"), and the button let go only once the game shows it gone (GRID_CANCEL_MS
     * between looks, 2 s at most): let go after a blind 250 ms, a frame stall had the button up first and the whole GRID
     * built (review 2026-11-15).
     */
    private void releaseAfterCancel(Runnable release) {
        send("act cancel");
        final long until = SystemClock.uptimeMillis() + 2000;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (placeGone() || SystemClock.uptimeMillis() >= until) release.run();
                else ui.postDelayed(this, 50);
            }
        }, GRID_CANCEL_MS);
    }

    /**
     * ONE tapped while a GRID is held: the GRID ends unplaced as gridCancel's does, and the building is picked again
     * once the button is up ("grid one", bardroid_buildmenu.lua), on ONE (Kailil, 2026-11-12: "I should be able to
     * cancel the grid by pressing one").
     */
    private void gridToOne() {
        // (its two corners kept: the building waits on ONE where it began, and GRID or LINE holds it again, restoreGrid)
        send(String.format(Locale.US, "grid one %.0f %.0f %.0f %.0f", gridStartX, gridStartY, gridX, gridY));
        gridCancel();
    }

    /**
     * GRID or LINE tapped while a GRID is held: BAR's keys for that shape (Shift+Alt a filled rectangle, Shift alone a
     * line), the drag changes shape where it is; the game's shape strip lights it ("grid shape").
     */
    private void gridShape(String shape) {
        shapeKeys(shape);
        send("grid shape " + shape);
    }

    /** BAR's build drag keys for a shape: Shift+Alt a filled rectangle, Shift+Alt+Ctrl a hollow one, Shift alone a line. */
    private void shapeKeys(String shape) {
        if ("line".equals(shape)) lineKeys();
        else if ("border".equals(shape)) holdKeys(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_CTRL_LEFT);
        else holdKeys(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_ALT_LEFT);
    }

    /**
     * GRID or LINE tapped with a GRID kept by ONE (the place file's "stash"): BAR's build drag held again from its first
     * corner to its far one, as that shape (Kailil, 2026-11-12: "If I press grid again or line, it shoukd restore the
     * grid").
     */
    private void restoreGrid(float[] stash, String shape) {
        runPlaceTap();
        gridStartX = stash[0]; gridStartY = stash[1];
        gridX = stash[2]; gridY = stash[3];
        send(String.format(Locale.US, "grid held %.0f %.0f", gridStartX, gridStartY));
        send("spot none");
        spotSentAt = -1;
        sentSpot = null;
        gridShape(shape);
        LorieView v = view();
        v.sendMouseEvent(gridStartX, gridStartY, InputStub.BUTTON_UNDEFINED, false, false);
        v.sendMouseEvent(gridStartX, gridStartY, InputStub.BUTTON_LEFT, true, false);
        v.sendMouseEvent(gridX, gridY, InputStub.BUTTON_UNDEFINED, false, false);
        gridHeld = true;
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /**
     * A GRID held while its building went some other way (the keyboard's Escape, the dock's Back, the pad, the game):
     * its button and keys let go of (GameActivity's 500 ms look). Only a finger coming down on the map looked before,
     * and one on the dock in pad mode or on the camera knob did not: meanwhile a mouse move was a drag and every key a
     * Shift+Alt one (release overhaul audit, 2026-11-21).
     */
    void gridCheck() {
        if (gridHeld && placeGone()) gridLetGo();
    }

    /** Lets go of everything (the building went, the app closes). */
    private void gridLetGo() {
        if (!gridHeld) return;
        gridHeld = false;
        view().sendMouseEvent(gridX, gridY, InputStub.BUTTON_LEFT, false, false);
        releaseKeys();
        send("grid free");
    }

    /** A tap while a GRID waits: PLACE, the cancel or rotate button, or two near each other place it. */
    private void gridTap(float vx, float vy) {
        float x = toX(vx), y = toY(vy);
        Place p = place();
        // (the two buttons first: upright PLACE is the whole panel around them)
        if (p != null && inside(p.cancel, x, y)) gridCancel();
        else if (p != null && inside(p.one, x, y)) gridToOne();
        else if (p != null && inside(p.gridBtn, x, y)) gridShape("grid");
        else if (p != null && inside(p.line, x, y)) gridShape("line");
        else if (p != null && inside(p.rotate, x, y)) send("act rotate_right");
        else if (p != null && inside(p.walls, x, y)) send("act walls_toggle");
        else if (p != null && inside(p.done, x, y)) gridPlace();
        else if (nearPlaceTap(vx, vy, downTime)) { placeTapX = -1; placeTapAt = -1; gridPlace(); }
        else { placeTapX = vx; placeTapY = vy; placeTapAt = SystemClock.uptimeMillis(); }
    }

    private static boolean inside(float[] r, float x, float y) {
        return r != null && x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3];
    }

    private static boolean insideAny(java.util.List<float[]> rs, float x, float y) {
        for (float[] r : rs) if (inside(r, x, y)) return true;
        return false;
    }

    private void sendSpot(float vx, float vy) {
        // (dragged on into the upright dock: held at its top edge, the building in sight; it went behind the dock)
        spotTo(toX(vx), toY(aboveDock(vx, vy)));
    }

    /** The building to X screen pixel (x, y): a "spot" line, and kept until the place file says where it is. */
    private void spotTo(float x, float y) {
        send(String.format(Locale.US, "spot %.0f %.0f", x, y));
        spotSentAt = SystemClock.uptimeMillis();
        sentSpot = new float[]{x, y};
        sentSpotWall = System.currentTimeMillis();
    }

    private float[] sentSpot;      // the last "spot" this app sent (X screen pixels); null after "spot none" or a place
    private long sentSpotWall;     // when (wall clock: the place file's time is compared with it)
    private static final long PLACE_ECHO_MS = 100;   // the place file this much newer than a "spot" line has it

    /**
     * Where the waiting building is now: the place file's spot, or the spot this app has just sent while that file is
     * older than it. A tap that moved the building and a drag within the double tap's time started from the old spot,
     * the file not yet written again, and took the building back there (review 2026-11-15).
     */
    private float[] spotNow(Place p) {
        if (sentSpot != null && placeFile.lastModified() < sentSpotWall + PLACE_ECHO_MS) return sentSpot;
        return p != null ? p.spot : null;
    }

    /**
     * The waiting building moved by part of the finger's way since the last move (X screen pixels, y down): the gain
     * from NUDGE_FINE to NUDGE_FAR by how far the finger is from where the drag began (smoothstep over NUDGE_RAMP).
     */
    private void nudgeTo(float vx, float vy) {
        if (vx == moveX && vy == moveY) return;
        float ramp = Math.max(1, NUDGE_RAMP * Math.min(view().getWidth(), view().getHeight()));
        float t = Math.min(1f, (float) Math.hypot(vx - nudgeFromX, vy - nudgeFromY) / ramp);
        float k = xPerViewPixel() * (NUDGE_FINE + (NUDGE_FAR - NUDGE_FINE) * t * t * (3 - 2 * t));
        float dx = (vx - moveX) * k, dy = (vy - moveY) * k;
        // (moved on toward the upright dock: held at its top edge, in sight; it went behind the dock, docktest)
        Dock d = dock();
        if (d != null && d.all != null) {
            // (and up to it when it slides sideways out of the split's gap into a block's columns: it stayed low, under
            // the block, PLACE clicking the block; review 2026-11-15)
            float lim = lowestFree(d, ptrX + dx);
            if (ptrY + dy > lim) dy = lim - ptrY;
        }
        moveX = vx; moveY = vy;
        spotSentAt = SystemClock.uptimeMillis();
        ptrX += dx; ptrY += dy;
        view().sendMouseEvent(ptrX, ptrY, InputStub.BUTTON_UNDEFINED, false, false);
        // (the spot where the pointer is, BAR's own blueprint: moved by the same steps the two drifted apart, from a
        // start read off the place file while the camera moved, and PLACE built at the app's green square beside the
        // blueprint; Kailil, 2026-11-13: "Not the two seperate square systems. Only 1 ... the proper vanilla system")
        send(String.format(Locale.US, "spotto %.0f %.0f", ptrX, ptrY));
        sentSpot = new float[]{ptrX, ptrY};   // (the newest spot sent: spotNow)
        sentSpotWall = System.currentTimeMillis();
    }

    /** The GRID's far corner (the pointer) moved by the finger's way since the last move. */
    private void gridTo(float vx, float vy) {
        float k = xPerViewPixel();
        if (vx == moveX && vy == moveY) return;
        gridX += (vx - moveX) * k;
        gridY += (vy - moveY) * k;
        Dock d = dock();   // (the far corner not behind the upright dock: the grid in sight)
        if (d != null && d.all != null) gridY = Math.min(gridY, lowestFree(d, gridX));
        view().sendMouseEvent(gridX, gridY, InputStub.BUTTON_UNDEFINED, false, false);
        moveX = vx; moveY = vy;
    }

    /**
     * The lowest X screen line a moved building or a GRID's far corner may reach at x (y down): the dock's top edge;
     * between the split dock's blocks the gap's foot, as aboveDock (both stopped at the blocks' top across the whole
     * width, so neither could reach the game between them; review 2026-11-15); beside the sideways dock the screen's
     * foot (the dock's own).
     */
    private float lowestFree(Dock d, float x) {
        if (x < d.all[0] || x > d.all[2]) return d.all[3] - 1;
        if (d.gap != null && x >= d.gap[0] && x <= d.gap[2]) return d.gap[3] - 1;
        return d.all[1] - 1;
    }

    /**
     * A building picked with LINE, GRID or BORDER: the drag lays it out with BAR's own build drag (the engine's
     * GuiHandler: no modifier a line, Alt a filled rectangle, Alt+Ctrl a hollow one; Shift queues them and keeps the
     * building picked). False: nothing picked, or ONE (the drag pans).
     */
    private boolean startShapeDrag() {
        Place p = place();
        String shape = p == null ? null : p.shape;
        if (shape == null || shape.equals("one")) return false;
        shapeKeys(shape);
        startLeftDrag();
        shapeDragging = true;   // (its corner held at the dock's top, as a box selection's: onMove, onUp)
        return true;
    }

    /**
     * A LINE's keys: Shift alone. QUEUE with INSERT holds Alt (altHeld), and Alt makes BAR's build drag a filled
     * rectangle: a LINE dragged under it laid out a whole grid (review 2026-11-15); Alt up for the drag, down again with
     * the keys (releaseKeys).
     */
    private void lineKeys() {
        holdKeys(KeyEvent.KEYCODE_SHIFT_LEFT);
        if (altHeld) view().sendKeyEvent(0, KeyEvent.KEYCODE_ALT_LEFT, false);
    }

    private void holdKeys(int... keys) {
        ui.removeCallbacks(keysUp);
        releaseKeys();
        heldKeys = keys;
        for (int k : keys) view().sendKeyEvent(0, k, true);
    }

    /**
     * A keyboard's own Shift, Alt or Ctrl let go of in X (GameActivity.handleKey): the keys this class holds pressed
     * again. They share X's keys: the keyboard's Shift let go of QUEUE's, which stayed lit while orders replaced queues
     * again (release overhaul audit, 2026-11-21). A LINE's drag under QUEUE+INSERT keeps Alt up (lineKeys).
     */
    void reassertKeys() {
        for (int k : heldKeys) view().sendKeyEvent(0, k, true);
        if (queueHeld) view().sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, true);
        // (with keys of a building's own held, QUEUE+INSERT's Alt is among them, or up for a LINE)
        if (altHeld && heldKeys.length == 0) view().sendKeyEvent(0, KeyEvent.KEYCODE_ALT_LEFT, true);
    }

    private void releaseKeys() {
        for (int i = heldKeys.length - 1; i >= 0; i--) view().sendKeyEvent(0, heldKeys[i], false);
        heldKeys = new int[0];
        if (queueHeld) view().sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, true);   // (QUEUE's Shift stays)
        if (altHeld) view().sendKeyEvent(0, KeyEvent.KEYCODE_ALT_LEFT, true);   // (and QUEUE with INSERT's Alt)
    }

    /**
     * The QUEUE button (bardroid_pad.lua, Kailil 2026-10-30: touch "doesn't have a way to add to queue"): Shift held while
     * it is on, so orders and buildings queue as with BAR's Shift key. Looked up at each touch and just after one, and
     * whenever the file says otherwise (padState).
     */
    private final Runnable applyQueue = () -> {
        padAt = 0;
        padState();
        // (the dock's INSERT, Kailil 2026-11-10: numpad* held, which bardroid_pad.lua binds to BAR's CommandInsert: an
        // order given meanwhile goes to the front of the queue; BAR's own key for it, Space, does more things held)
        if (insertWanted != insertHeld) {
            insertHeld = insertWanted;
            view().sendKeyEvent(0, KeyEvent.KEYCODE_NUMPAD_MULTIPLY, insertHeld);
        }
        if (altWanted != altHeld) {
            altHeld = altWanted;
            boolean altHere = false;
            for (int k : heldKeys) altHere |= k == KeyEvent.KEYCODE_ALT_LEFT;
            if (!altHere) view().sendKeyEvent(0, KeyEvent.KEYCODE_ALT_LEFT, altHeld);
        }
        if (queueWanted == queueHeld) return;
        queueHeld = queueWanted;
        boolean shiftHere = false;
        for (int k : heldKeys) shiftHere |= k == KeyEvent.KEYCODE_SHIFT_LEFT;
        if (!shiftHere) view().sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, queueHeld);
    };

    /** The building picked in the app's build menu (bardroid_buildmenu.lua writes bardroid_place.txt). */
    private static final class Place {
        String shape;      // one, line, grid or border
        float[] done, rotate, cancel;   // its PLACE, rotate and cancel buttons: x0 y0 x1 y1, X screen pixels
        float[] walls;     // a sentry's walls on or off, between rotate and cancel upright (bardroid_walls.lua); null: none
        float[] one;       // the dock's ONE (a GRID held: back to ONE, gridToOne)
        float[] line, gridBtn;   // the dock's LINE and GRID (a GRID held: switched, gridShape; one kept: back, restoreGrid)
        float[] stash;     // a GRID kept by ONE: its first and far corner on the screen now (x0 y0 x1 y1)
        float[] spot;      // where the spot a tap picked is on the screen now; null: none (or off the screen)
        float spotR;       // the building's size there (X screen pixels from its middle)
    }

    /**
     * The building picked, its shape, buttons and spot ("place <shape>", "done x0 y0 x1 y1", "rotate ...", "cancel ...",
     * "spot x y r" in bardroid_place.txt, written again every second while one is picked); null: none picked, no game,
     * or an old file.
     */
    private Place place() {
        if (!gameWidgetRunning() || System.currentTimeMillis() - placeFile.lastModified() > HOVER_STALE_MS) return null;
        String text = readSmall(placeFile);
        if (text == null) return null;
        Place p = null;
        try {
            for (String line : text.split("\n")) {
                String[] f = line.trim().split(" ");
                if (f[0].equals("place") && f.length == 2 && !f[1].equals("none")) {
                    p = new Place();
                    p.shape = f[1];
                } else if (p != null && f.length == 5 && (f[0].equals("done") || f[0].equals("rotate") || f[0].equals("cancel")
                        || f[0].equals("one") || f[0].equals("line") || f[0].equals("gridb") || f[0].equals("stash")
                        || f[0].equals("walls"))) {
                    float[] r = {Float.parseFloat(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3]), Float.parseFloat(f[4])};
                    if (f[0].equals("done")) p.done = r;
                    else if (f[0].equals("rotate")) p.rotate = r;
                    else if (f[0].equals("walls")) p.walls = r;
                    else if (f[0].equals("one")) p.one = r;
                    else if (f[0].equals("line")) p.line = r;
                    else if (f[0].equals("gridb")) p.gridBtn = r;
                    else if (f[0].equals("stash")) p.stash = r;
                    else p.cancel = r;
                } else if (p != null && f[0].equals("spot") && (f.length == 3 || f.length == 4)) {
                    p.spot = new float[]{Float.parseFloat(f[1]), Float.parseFloat(f[2])};
                    if (f.length == 4) p.spotR = Float.parseFloat(f[3]);
                }
            }
        } catch (NumberFormatException e) { return null; }
        return p;
    }

    private long spotSentAt = -1;   // when this app last put a building somewhere (the game writes it back a frame later)

    /** At a touch's start: ONE picked, a building waiting (not one a tap put down just now), the finger on it. */
    private void placeState() {
        Place p = place();
        placingOne = p != null && "one".equals(p.shape);
        boolean waiting = placingOne && (p.spot != null
                || (spotSentAt >= 0 && SystemClock.uptimeMillis() - spotSentAt < HOVER_STALE_MS));
        // (a quick second touch after a tap that put the building down moves it under the finger again: "a second
        // (delayed) touch" nudges)
        waitingAtDown = waiting && !(placeTapAt >= 0 && placeTapSpot != null && downTime - placeTapAt <= doubleTapMs);
    }

    private boolean nearPlaceTap(float vx, float vy, long when) {
        return placeTapX >= 0 && when - placeTapAt <= doubleTapMs && Math.hypot(vx - placeTapX, vy - placeTapY) <= slop * 2;
    }

    /** The tap before, which waited for a second one, moves its building now. */
    private void runPlaceTap() {
        Runnable r = placeTapLater;
        if (r == null) return;
        ui.removeCallbacks(r);
        placeTapLater = null;
        r.run();
    }

    /**
     * A tap on the map with ONE picked: with no building waiting it goes there; with one waiting it moves there unless
     * a second tap follows; a double tap sends the waiting building, or the one the first tap put down.
     */
    private void tapOne(float vx, float vy, Place place) {
        float x = toX(vx), y = toY(vy);
        if (nearPlaceTap(vx, vy, downTime)) {
            Runnable firstMove = placeTapLater;   // (the first tap would have moved a waiting building: not now)
            if (firstMove != null) { ui.removeCallbacks(firstMove); placeTapLater = null; }
            float[] fallback = placeTapSpot;
            placeTapX = -1; placeTapAt = -1; placeTapSpot = null;
            sendPlaced(place, fallback);
            return;
        }
        placeTapX = vx; placeTapY = vy; placeTapAt = SystemClock.uptimeMillis();
        boolean waiting = place.spot != null
                || (spotSentAt >= 0 && SystemClock.uptimeMillis() - spotSentAt < HOVER_STALE_MS);
        if (waiting) {
            placeTapSpot = null;
            placeTapLater = () -> {
                placeTapLater = null;
                spotTo(x, y);
            };
            ui.postDelayed(placeTapLater, doubleTapMs);
        } else {
            placeTapSpot = new float[]{x, y};
            spotTo(x, y);
        }
    }

    /**
     * The building at its spot. With QUEUE on a Shift click: it joins the builders' queue and stays picked. Without, a
     * plain click: it takes the place of their orders and BAR lets go of it, as a mouse's click does (Kailil,
     * 2026-11-19: "if queue is not toggled, placing buildings should overwerite the queue fully and only do the build
     * task. like the vanilla behavior"; it was a Shift click either way, picked again after). fallback: where a tap just
     * put it, before the game said so.
     */
    private void sendPlaced(Place p, float[] fallback) {
        lastTapX = -1; doubleTapX = -1;
        float[] s = p.spot != null ? p.spot : fallback;
        if (s == null) return;
        final boolean queued = queueHeld;
        // (the engine reads the keys once a frame: Shift down a frame before the click and after it, or the building
        // takes the place of the builder's orders instead of joining them; without QUEUE every key up)
        if (queued) holdKeys(KeyEvent.KEYCODE_SHIFT_LEFT);
        else {
            ui.removeCallbacks(keysUp);
            releaseKeys();
        }
        // (and the pointer on the spot frames before the click: BAR's Extractor Snap works a mex's place out from where
        // the pointer is in its Update and takes the click only when the pointer last drew over the map; moved there from
        // PLACE and clicked at once, a mex went down unsnapped, off its metal: "very finicky", Kailil 2026-11-10)
        view().sendMouseEvent(s[0], s[1], InputStub.BUTTON_UNDEFINED, false, false);
        placedClick = () -> {
            placedClick = null;
            if (pregame()) {
                // Before the game BAR's pregame queue (gui_pregame_build.lua) works the spot out in its Update, 30 times
                // a second, while the button is down: a click with nothing between press and release queued nothing
                // (2026-11-09). The button held a few frames, as a hand's click is.
                LorieView v = view();
                v.sendMouseEvent(s[0], s[1], InputStub.BUTTON_UNDEFINED, false, false);
                v.sendMouseEvent(s[0], s[1], InputStub.BUTTON_LEFT, true, false);
                placedRelease = () -> {
                    placedRelease = null;
                    view().sendMouseEvent(s[0], s[1], InputStub.BUTTON_LEFT, false, false);
                    ui.postDelayed(keysUp, GRID_KEYS_MS);
                    // (held touches once Shift is up too: BAR's pregame puts the building away when Shift comes up
                    // before its Update has queued it, and the next touch let the keys go at once; dev phone 2026-11-16)
                    if (!heldTouches.isEmpty()) {
                        replayLater = true;
                        ui.postDelayed(replayAfterKeys, GRID_KEYS_MS + REPLAY_AFTER_KEYS_MS);
                    }
                };
                ui.postDelayed(placedRelease, PREGAME_CLICK_MS);
            } else {
                clickAt(s[0], s[1]);
                ui.postDelayed(keysUp, GRID_KEYS_MS);
                replayHeldTouches();   // (the game began while it waited: touches held for it, holdTouch)
            }
            // (QUEUE's Shift stays: the building stays picked; without QUEUE BAR let go of it with the plain click and it
            // stays let go, as a mouse's; "spot placed" picked it again after the Shift click. "given": the spot's done
            // with, and a spot BAR refused is said, bardroid_touch.lua)
            send("spot given");
            sentSpot = null;
        };
        ui.postDelayed(placedClick, PLACE_SETTLE_MS);
        spotSentAt = -1;
    }

    private static final long PLACE_SETTLE_MS = 150;    // PLACE: Shift down and the pointer on the spot this long first
    private static final long PREGAME_CLICK_MS = 120;   // a building's click before the game: the button down this long
    private Runnable placedClick;   // a building's click, waiting for its Shift
    private Runnable placedRelease; // its button coming up (before the game)
    // (touches that came while a building's click before the game held its button, played once it is up)
    private final java.util.ArrayList<MotionEvent> heldTouches = new java.util.ArrayList<>();
    private static final int HELD_TOUCHES_MAX = 400;
    private static final long REPLAY_AFTER_KEYS_MS = 40;   // held touches played this long after the click's keys are up
    private boolean replayLater;   // held touches wait for the click's keys (replayAfterKeys)
    private final Runnable replayAfterKeys = () -> { replayLater = false; replayHeldTouches(); };

    /**
     * Whether this touch waits for a building's click before the game: BAR's pregame queue takes the building only
     * once its Update has seen the button down at the spot and then up with Shift still held (sendPlaced). A touch soon
     * after PLACE let the button up at once (finishPlacedClick) and the keys with it: the building was dropped, 5 of 6
     * on the dev phone (2026-11-16, review 2026-11-15). Its events are kept and played in order once the button and
     * the keys are up, ~0.4 s at most.
     */
    private boolean holdTouch(MotionEvent e) {
        boolean busy = placedRelease != null || replayLater || (placedClick != null && pregame());
        if (!busy && heldTouches.isEmpty()) return false;
        if (heldTouches.size() < HELD_TOUCHES_MAX) heldTouches.add(MotionEvent.obtain(e));
        if (!busy) replayHeldTouches();   // (a click finished some other way: play them now)
        return true;
    }

    private void replayHeldTouches() {
        if (heldTouches.isEmpty()) return;
        java.util.ArrayList<MotionEvent> todo = new java.util.ArrayList<>(heldTouches);
        heldTouches.clear();
        for (MotionEvent m : todo) {
            onTouch(m);
            m.recycle();
        }
    }

    /** The click now, before the next touch moves the pointer away. */
    private void finishPlacedClick() {
        Runnable r = placedClick;
        if (r != null) {
            ui.removeCallbacks(r);
            r.run();
        }
        r = placedRelease;
        if (r != null) {
            ui.removeCallbacks(r);
            r.run();
        }
    }

    /** A left click at X screen pixel (x, y). */
    private void clickAt(float x, float y) {
        LorieView v = view();
        v.sendMouseEvent(x, y, InputStub.BUTTON_UNDEFINED, false, false);
        v.sendMouseEvent(x, y, InputStub.BUTTON_LEFT, true, false);
        v.sendMouseEvent(x, y, InputStub.BUTTON_LEFT, false, false);
    }

    private void startLeftDrag() {
        state = State.LEFT_DRAG;
        shapeDragging = false;   // (startShapeDrag sets it after)
        areaDragging = false;    // (startAreaDrag too)
        if (secondTap) lastTapX = -1;   // the tap before a box select does not start a double click
        press(downX, downY, InputStub.BUTTON_LEFT, true);
        moveCursor(curX, curY);
    }

    private void startPan() {
        state = State.PAN;
        panX = downX; panY = downY;
        panTo(curX, curY);   // catch up with the finger
    }

    private void panTo(float x, float y) {
        if (x == panX && y == panY) return;
        sendPan(panX, panY, x, y);
        panX = x; panY = y;
    }

    private void flingIfFast() {
        if (velocity == null) return;
        velocity.computeCurrentVelocity(1000);
        float vx = velocity.getXVelocity(firstId), vy = velocity.getYVelocity(firstId);
        if (Math.hypot(vx, vy) < minFling) return;
        // glide around the screen centre: a point near the edge would hit the clamp (or the sky) on the way
        LorieView v = view();
        Rect vp = v.getInputViewport();
        flingX = v.getLeft() + vp.exactCenterX(); flingY = v.getTop() + vp.exactCenterY();
        flingVx = vx; flingVy = vy;
        gliding = true;
        ui.postDelayed(fling, FLING_FRAME_MS);
    }

    private void beginTwoFinger(MotionEvent e, State next) {
        state = next;
        idA = e.getPointerId(0); idB = e.getPointerId(1);
        lastCx = (e.getX(0) + e.getX(1)) / 2; lastCy = (e.getY(0) + e.getY(1)) / 2;
        lastDist = dist(e, 0, 1);
        lastAngle = angle(e, 0, 1);
        zoomAcc = 0; rotateAcc = 0; rotating = false;
    }

    /**
     * Which two-finger gesture this is, once a finger has moved past the slop (null: not clear yet). Both fingers moving
     * up or down together, without pinching or twisting, is a tilt (as in map apps), however the fingers sit; the rest
     * pans, zooms and twists. Kailil (2026-10-26): tilting took "super careful and deliberate" fingers side by side,
     * decided at the first finger's first slop: now the slower finger gets up to TILT_DECIDE_SLOPS slops to follow.
     */
    private State twoFingerKind(MotionEvent e) {
        float[] sa = starts.get(e.getPointerId(0)), sb = starts.get(e.getPointerId(1));
        if (sa == null || sb == null) return State.TWO_FINGER;
        float ax = e.getX(0) - sa[0], ay = e.getY(0) - sa[1], bx = e.getX(1) - sb[0], by = e.getY(1) - sb[1];
        float cx = (ax + bx) / 2, cy = (ay + by) / 2;
        double spread = Math.abs(dist(e, 0, 1) - Math.hypot(sa[0] - sb[0], sa[1] - sb[1]));
        double twist = Math.abs(Math.IEEEremainder(angle(e, 0, 1) - Math.atan2(sb[1] - sa[1], sb[0] - sa[0]), 2 * Math.PI));
        boolean vertical = Math.abs(cy) > 1.2f * Math.abs(cx) && spread < 0.6 * Math.abs(cy) && twist < ROTATE_START;
        if (vertical && ay * by > 0 && Math.min(Math.abs(ay), Math.abs(by)) > slop / 3) return State.TILT;
        double most = Math.max(Math.hypot(ax, ay), Math.hypot(bx, by));
        if (vertical && ay * by >= 0 && most < TILT_DECIDE_SLOPS * slop) return null;   // the other finger may follow
        return State.TWO_FINGER;
    }

    /**
     * Two fingers after the hold, or three fingers: once the middle of the fingers has moved SWIPE_SCREEN of the screen's
     * shorter side, the direction picks the action (once a gesture).
     */
    private void swipe(MotionEvent e) {
        float sx = 0, sy = 0, x = 0, y = 0;
        int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            float[] s = starts.get(e.getPointerId(i));
            if (s == null) continue;
            sx += s[0]; sy += s[1]; x += e.getX(i); y += e.getY(i); n++;
        }
        if (n == 0) return;
        float dx = (x - sx) / n, dy = (y - sy) / n;
        LorieView v = view();
        if (Math.hypot(dx, dy) < Math.max(3 * slop, SWIPE_SCREEN * Math.min(v.getWidth(), v.getHeight()))) return;
        boolean three = state == State.THREE;
        String name = Math.abs(dx) > Math.abs(dy)
                ? (dx > 0 ? (three ? "idle_next" : "fight") : (three ? "idle_prev" : "stop"))
                : (dy < 0 ? (three ? "overview_in" : "select_all") : (three ? "commander_view" : "deselect"));
        state = State.DONE;
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        act(name);
    }

    /**
     * A game action for the widget (bardroid_touch.lua ACTIONS); in the lobby only speak to chat's and the pad's D-pad
     * ("voice_*", "lobby_*": bardroid_lobby_touch.lua reads the same log).
     */
    /**
     * Android's Back in a game with the touch dock (Kailil, 2026-11-20: from anywhere it clears the unit selection, back
     * to the dock's own row, Commander, base, pings ...; pressed again there, BAR's leave-battle path with its "are you
     * sure"). At the home grid with nothing to put away (the dock file's "back" line): "quit", BAR's quit question,
     * asked by the engine's quit request as the window's close button (SIGTERM, Proc.endEngine's first step: Top Bar
     * Buttons' AllowQuit answers with its Stay / Resign / Quit); "lobby", the dock shows BAR's lobby over the game, no
     * Escape after it. Else the dock told to go home (bardroid_portrait.lua SP.back).
     * @return true: done here; false: the caller sends Escape as before (BAR's own command, its chat, its windows)
     */
    boolean back() {
        if (input.mouse()) return false;   // (BAR as on a PC: Escape)
        dockReadAt = 0;   // (read now: a pick made in the last 100 ms is not home)
        Dock d = dock();
        if (d == null) return false;   // (no dock: a BAR window over the game, the lobby over it, a pad or a mouse)
        if ("quit".equals(d.back)) {
            java.util.List<Integer> pids = Proc.enginePids();
            for (int pid : pids) {
                try { android.system.Os.kill(pid, android.system.OsConstants.SIGTERM); } catch (Exception ignored) {}
            }
            Log.i("touch", "Back at the dock's home grid: BAR's quit question (the engine's quit request, pid " + pids + ")");
            return true;
        }
        act("dock_back");
        // ("dock": the dock put something away (units picked, an order, a menu): no Escape after it, which opened BAR's
        // lobby over a lobby game with units picked; the touch playtest NB3-6, RC 0.2.0 item 5)
        return "lobby".equals(d.back) || "dock".equals(d.back);
    }

    private void act(String name) {
        if (gameWidgetRunning() || name.startsWith("voice_") || name.startsWith("lobby_")) send("act " + name);
    }

    private boolean nearLastTap(float x, float y) {
        float tol = slop * 2 * xPerViewPixel();
        return lastTapX >= 0 && SystemClock.uptimeMillis() - lastTapTime <= doubleTapMs
                && Math.abs(x - lastTapX) <= tol && Math.abs(y - lastTapY) <= tol;
    }

    private void tap(float vx, float vy) {
        // (a tap on the dock's menu: the key tick of Android's own buttons, as FIRE has it; Android leaves it out when
        // touch vibration is off in its settings)
        if (inDock) view().performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (gridHeld) { gridTap(vx, vy); return; }
        Place place = place();
        if (place != null && place.stash != null) {   // (a GRID kept by ONE: GRID or LINE holds it again)
            String s = inside(place.gridBtn, toX(vx), toY(vy)) ? "grid" : inside(place.line, toX(vx), toY(vy)) ? "line" : null;
            if (s != null) { restoreGrid(place.stash, s); return; }
        }
        if (place != null && tapBuilding(vx, vy, place, hoverAt(vx, vy), HOVER_ASKS)) return;
        runPlaceTap();
        // (Area Mex armed, a tap on the map: held for a drag that may follow, holdAreaTap)
        if (!inDock && place == null && dockAreaOnly()) {
            int h = hoverAt(vx, vy);   // (not on BAR's interface, nor on one of its button panels)
            if (h != HOVER_INTERFACE && h != HOVER_TAP) {
                holdAreaTap(vx, vy);
                return;
            }
        }
        clickWhenSeen(vx, vy, HOVER_ASKS);
    }

    /**
     * The click once the game has had a frame with the pointer at the tap (the widget's answer for that point): BAR's
     * top bar takes a press only where its Update saw the pointer (hoveringTopbar), and a quick tap, or any tap in a
     * slow late-game frame, moved the pointer and clicked within one frame: the click went to the map behind the bar
     * and the selection was gone (dev phone, 2026-11-03). Asks for up to HOVER_WAIT_MS, then clicks all the same; a
     * new touch clicks it at once (finishWaitingTap). Not in the lobby (no game widget).
     */
    private void clickWhenSeen(float vx, float vy, int asks) {
        if (asks > 0 && gameWidgetRunning() && hoverAt(vx, vy) == HOVER_UNKNOWN) {
            waitX = vx; waitY = vy;
            waitingTap = () -> {
                waitingTap = null;
                clickWhenSeen(vx, vy, asks - 1);
            };
            ui.postDelayed(waitingTap, HOVER_WAIT_MS / HOVER_ASKS);
            return;
        }
        clickTap(vx, vy);
    }

    private static final int HOVER_ASKS = 8;   // a tap with a building picked asks this often, HOVER_WAIT_MS in all
    private Runnable waitingTap;   // such a tap still waiting for the game's answer, and its point (view pixels)
    private float waitX, waitY;

    /**
     * A tap still waiting for the game's answer is decided at the next touch down, with the answer there is by then
     * (none: the click, as after the wait): the next touch moves the pointer, so the answer for the tap's point could
     * no longer come, and the click came 250 ms later, in the middle of the new gesture (a drag's button held).
     */
    private void finishWaitingTap() {
        if (waitingTap == null) return;
        ui.removeCallbacks(waitingTap);
        waitingTap = null;
        Place p = place();
        if (p == null || !tapBuilding(waitX, waitY, p, hoverAt(waitX, waitY), 0)) clickTap(waitX, waitY);
    }
    /**
     * A tap with a building picked: true when it was PLACE or picked the spot (or will be decided shortly). Where the
     * game has not yet said whether the point is on its interface (a quick tap, a slow frame late in a game), it asks
     * again for up to HOVER_WAIT_MS before the tap becomes a click: a plain click on the map would place the building
     * at once, without PLACE.
     */
    private boolean tapBuilding(float vx, float vy, Place place, int hover, int asks) {
        float x = toX(vx), y = toY(vy);
        float[] d = place.done;
        // (not on rotate, cancel or walls: upright PLACE is the whole panel around them; the build menu copy's click does those)
        if (d != null && x >= d[0] && x <= d[2] && y >= d[1] && y <= d[3]
                && !inside(place.rotate, x, y) && !inside(place.cancel, x, y) && !inside(place.walls, x, y)) {
            // PLACE: the building at the spot, and it stays picked for the next (Shift held)
            lastTapX = -1; doubleTapX = -1;
            runPlaceTap();
            if (place.spot != null) sendPlaced(place, null);
            return true;
        }
        if (hover == HOVER_UNKNOWN && asks > 0) {
            waitX = vx; waitY = vy;
            waitingTap = () -> {
                waitingTap = null;
                Place p = place();
                if (p == null || !tapBuilding(vx, vy, p, hoverAt(vx, vy), asks - 1)) clickTap(vx, vy);
            };
            ui.postDelayed(waitingTap, HOVER_WAIT_MS / HOVER_ASKS);
            return true;
        }
        if (hover == HOVER_MAP) {   // the spot: the building shows there until PLACE
            lastTapX = -1; doubleTapX = -1;
            if ("one".equals(place.shape)) {
                tapOne(vx, vy, place);
                return true;
            }
            spotTo(x, y);
            return true;
        }
        return false;
    }

    /** A tap as a left click; a quick second one a double click, a third the type on the whole map. */
    private void clickTap(float vx, float vy) {
        float x = toX(vx), y = toY(vy);
        float tol = slop * 2 * xPerViewPixel();
        long now = SystemClock.uptimeMillis();
        // A third quick tap: the double click's unit types on the whole map. No click (it would select one unit).
        if (doubleTapX >= 0 && now - doubleTapTime <= doubleTapMs && Math.abs(x - doubleTapX) <= tol
                && Math.abs(y - doubleTapY) <= tol && gameWidgetRunning()) {
            doubleTapX = -1;
            act("type_all");
            return;
        }
        // A double click needs both clicks on the same pixel; fingers land a few pixels apart.
        if (nearLastTap(x, y)) {
            x = lastTapX; y = lastTapY;
            lastTapX = -1;
            doubleTapX = x; doubleTapY = y; doubleTapTime = now;
        } else {
            doubleTapX = -1;
            lastTapX = x; lastTapY = y; lastTapTime = SystemClock.uptimeMillis();
        }
        LorieView v = view();
        v.sendMouseEvent(x, y, InputStub.BUTTON_UNDEFINED, false, false);
        v.sendMouseEvent(x, y, InputStub.BUTTON_LEFT, true, false);
        v.sendMouseEvent(x, y, InputStub.BUTTON_LEFT, false, false);
    }

    private void press(float vx, float vy, int button, boolean down) {
        LorieView v = view();
        float x = toX(vx), y = toY(vy);
        v.sendMouseEvent(x, y, InputStub.BUTTON_UNDEFINED, false, false);
        v.sendMouseEvent(x, y, button, down, false);
    }

    private void moveCursor(float vx, float vy) {
        view().sendMouseEvent(toX(vx), toY(vy), InputStub.BUTTON_UNDEFINED, false, false);
    }

    private void wheel(float vx, float vy, float dy) {
        moveCursor(vx, vy);
        view().sendMouseWheelEvent(0, dy);
    }

    /** The map point under view pixel (x0, y0) moves to (x1, y1). */
    private void sendPan(float x0, float y0, float x1, float y1) {
        send(String.format(Locale.US, "pan %.1f %.1f %.1f %.1f", toX(x0), toY(y0), toX(x1), toY(y1)));
    }

    /** The gamepad camera's stick state (ControllerBridge, any thread): the widget moves the camera every frame. */
    void padLine(String line) { send(line); }

    /** A gamepad button's game action (ControllerBridge, any thread). */
    void padAct(String name) { act(name); }

    private Runnable voicePing;
    /** What holding the dock's PING does (GameActivity: VoiceChat for a ping's label). */
    void setVoicePing(Runnable r) { voicePing = r; }

    /** Whether view point (x, y) is on the dock's PING (bardroid_portrait.lua's "ping" rect). */
    private boolean onPing(float x, float y) {
        Dock d = dock();
        return d != null && d.ping != null && inside(d.ping, toX(x), toY(y));
    }

    // PING tapped: its own tap (the map's next tap a ping) once no second follows within THREE_DOUBLE_MS; a second makes
    // it CHAT, speak to chat (Kailil, 2026-11-12: "double tap the ping button and it changes it to a chat button ... It
    // will engage the voice chat chat system we built. Then after chat is sent. The button changes back to saying ping")
    private Runnable pingTapLater;
    private void pingTap(float x, float y) {
        if (pingTapLater != null) {
            ui.removeCallbacks(pingTapLater);
            pingTapLater = null;
            act("dock_chat");
            if (voiceChat != null) voiceChat.run();
            return;
        }
        pingTapLater = () -> { pingTapLater = null; tap(x, y); };
        ui.postDelayed(pingTapLater, THREE_DOUBLE_MS);
    }

    private Runnable voiceChat;
    // a three-finger tap: speak to chat unless a second one follows within THREE_DOUBLE_MS (Kailil, 2026-11-06: "Change
    // it to single tap three fingers only. And double tap brings up the regular keyboard")
    private long threeTapAt = -1;
    private final Runnable threeTapVoice = this::voiceAfterTap;
    private void voiceAfterTap() { threeTapAt = -1; if (voiceChat != null) voiceChat.run(); }
    /** What a three-finger tap does (GameActivity: speak to chat, VoiceChat). */
    void setVoiceChat(Runnable r) { voiceChat = r; }
    private java.util.function.BooleanSupplier voiceListening;
    /** Whether speak to chat listens (a sideways swipe meanwhile picks the channel). */
    void setVoiceListening(java.util.function.BooleanSupplier s) { voiceListening = s; }

    /**
     * Words said (VoiceChat), hex-encoded so no word can read as another line: for the chat (bardroid_chat.lua) or, ping,
     * a ping's label (bardroid_pad.lua). While a game's widget runs the chat's line is "voicegame": only the game's chat
     * takes it. The lobby (bardroid_lobby_touch.lua, LuaMenu, still loaded during a game and reading the same log) takes
     * only "voice", so words said in a game no longer reach the server room too (Kailil, 2026-11-08: "When in game, the
     * voice chat should only send messages to the game chat").
     */
    void voice(String text, boolean ping) {
        byte[] b = text.replace('\n', ' ').getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Boolean atStart = voiceGameAtStart;
        voiceGameAtStart = null;
        boolean game = atStart != null ? atStart : gameWidgetRunning();
        StringBuilder hex = new StringBuilder(b.length * 2 + 10)
                .append(ping ? "voiceping " : (game ? "voicegame " : "voice "));
        for (byte x : b) hex.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        send(hex.toString());
    }

    // whether a game's widget ran as listening began (voiceStarted): its words go to that game's chat even when they come
    // in after the game ended and the lobby is back (picked as they came, a "good game" said at the end went to the
    // lobby's server room; review 2026-11-15)
    private volatile Boolean voiceGameAtStart;
    /** Speak to chat began listening (GameActivity's VoiceChat.Sink): its words' place fixed now. */
    void voiceStarted() { voiceGameAtStart = gameWidgetRunning(); }

    private final File padFile = new File(widgetDir, "bardroid_pad.txt");
    private volatile String padFocus = "none", armed = "none";
    private volatile boolean pregame;
    /**
     * The menu that has the gamepad: "build", "orders" or "none" (bardroid_pad.lua writes bardroid_pad.txt, again every
     * second while a menu has it, an order is picked or the game has not started). Any thread.
     */
    String padFocus() { padState(); return padFocus; }
    /** The game has not started yet (bardroid_pad.txt). Any thread. */
    boolean pregame() { padState(); return pregame; }
    /** The order picked: "build", "area" (an area only: area mex), "unitarea", "other" or "none". Any thread. */
    String armed() { padState(); return armed; }
    private void padState() {   // (read at most every 100 ms: the pad asks each tick)
        long now = SystemClock.uptimeMillis();
        if (now - padAt < 100) return;
        padAt = now;
        String text = gameWidgetRunning() && System.currentTimeMillis() - padFile.lastModified() <= HOVER_STALE_MS
                ? readSmall(padFile) : null;
        String focus = "none", picked = "none", mode = "none";
        boolean before = false, queue = false, insert = false, alt = false, riding = false;
        int keys = -1;
        String keyName = "";
        float[] at = null;
        if (text != null) {
            for (String line : text.split("\n")) {
                String[] f = line.trim().split(" ");
                if (f.length == 3 && f[0].equals("clickat")) {
                    try { at = new float[] {Float.parseFloat(f[1]), Float.parseFloat(f[2])}; } catch (NumberFormatException e) { at = null; }
                }
                if (f.length == 3 && f[0].equals("key")) {
                    try { keys = Integer.parseInt(f[1]); keyName = f[2]; } catch (NumberFormatException e) { keys = -1; }
                }
                if (f.length != 2) continue;
                if (f[0].equals("modal")) mode = f[1];
                if (f[0].equals("focus")) focus = f[1];
                if (f[0].equals("pregame")) before = f[1].equals("1");
                if (f[0].equals("armed")) picked = f[1];
                if (f[0].equals("queue")) queue = f[1].equals("1");
                if (f[0].equals("insert")) insert = f[1].equals("1");
                if (f[0].equals("alt")) alt = f[1].equals("1");
                if (f[0].equals("fp")) riding = f[1].equals("1");
                if (f[0].equals("click")) {
                    try { padClicks = Integer.parseInt(f[1]); } catch (NumberFormatException e) { /* the last one stands */ }
                }
                if (f[0].equals("drawspeed")) {
                    try { drawSpeed = Float.parseFloat(f[1]); } catch (NumberFormatException e) { /* the last one stands */ }
                }
            }
        }
        padFocus = focus;
        pregame = before;
        armed = picked;
        padModal = mode;
        clickPoint = at;
        if (queue != queueWanted || insert != insertWanted || alt != altWanted) {   // (the widget let go of one, the pad
            // in use: no touch comes to look it up)
            queueWanted = queue;
            insertWanted = insert;
            altWanted = alt;
            ui.post(applyQueue);
        }
        if (riding != firstPerson) {
            firstPerson = riding;
            ui.post(() -> showCursor(cursorWanted));
        }
        // a key the widget asks for ("key <n> first|last", bardroid_pad.lua queueKey: the portrait dock's remove buttons):
        // the one BAR's Command Queue Manager has bound for the next order off, or the last; once per n (a new game's
        // count starts again from 0: taken as it is)
        if (keys >= 0) {
            synchronized (keyLock) {
                if (keysSeen >= 0 && keys > keysSeen) {
                    final int code = keyName.equals("last") ? KeyEvent.KEYCODE_NUMPAD_DIVIDE : KeyEvent.KEYCODE_INSERT;
                    ui.post(() -> { view().sendKeyEvent(0, code, true); view().sendKeyEvent(0, code, false); });
                }
                keysSeen = keys;
            }
        }
    }
    private final Object keyLock = new Object();
    private int keysSeen = -1;   // (keyLock)
    private volatile boolean firstPerson;
    /** The gamepad rides a unit (bardroid_padfp.lua). Any thread. */
    boolean firstPerson() { padState(); return firstPerson; }
    private volatile int padClicks;
    /** Clicks in the middle the game has asked of the pad so far (bardroid_pad.lua: an order it could not give). Any thread. */
    int clicks() { padState(); return padClicks; }
    private volatile float[] clickPoint;
    /** Where the last click asked of the pad goes if not the middle: x, y as fractions of the screen, or null. Any thread. */
    float[] clickAt() { padState(); return clickPoint; }
    private volatile String padModal = "none";
    /** The pad's own mode: "dgun" (v0.8.5's D-gun mode), "share" (the share list) or "none" (bardroid_pad.lua). Any thread. */
    String padModal() { padState(); return padModal; }
    private volatile float drawSpeed = 1;
    /** The pointer's speed while drawing, for the camera's zoom (bardroid_padspeed.lua). Any thread. */
    float drawSpeed() { padState(); return drawSpeed; }

    /** Where the pointer is by the game's last answer (bardroid_hover.txt, X screen pixels); null: no answer. Any thread. */
    float[] pointerAt() {
        if (!gameWidgetRunning()) return null;
        String text = readSmall(hoverFile);
        String[] f = text == null ? new String[0] : text.trim().split(" ");
        if (f.length != 3) return null;
        try { return new float[]{Float.parseFloat(f[0]), Float.parseFloat(f[1])}; } catch (NumberFormatException e) { return null; }
    }

    private volatile long interfaceAt;
    private volatile boolean onInterface;
    /** The game's last answer for the pointer, wherever it is: over the interface (read at most every 100 ms). Any thread. */
    boolean pointerOnInterface() {
        long now = SystemClock.uptimeMillis();
        if (now - interfaceAt >= 100) {
            String text = readSmall(hoverFile);
            String[] f = text == null ? new String[0] : text.trim().split(" ");
            onInterface = f.length == 3 && (f[2].equals("1") || f[2].equals("2"));
            interfaceAt = now;
        }
        return onInterface;
    }

    private static String readSmall(File file) {
        // (the whole file, up to 8 KB: at a fixed 320 bytes the dock file's last lines were lost once it grew past
        // them, the tide's "live" box sideways for one thumb at 343: its first tap moved the camera pad instead,
        // dev phone 2026-11-16; a little room over its length for a write between the two)
        byte[] b = new byte[(int) Math.max(64, Math.min(8192, file.length() + 64))];
        int n = 0, r;
        try (FileInputStream in = new FileInputStream(file)) {
            while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
        } catch (IOException e) { return null; }
        return n <= 0 ? null : new String(b, 0, n, StandardCharsets.US_ASCII);
    }

    private final InputMode input = InputMode.NOW;
    private boolean wasPad;          // the pad had the game (its ways in the widgets end with "act fingers")
    private boolean anyInput;        // any since this screen came up (assumeFingers)
    private long inputSentAt;
    private Runnable onMode;
    /** Run on the UI thread whenever the controls change over (GameActivity: the gamepad's pump, a note). */
    void setOnMode(Runnable r) { onMode = r; }

    /**
     * An input used (UI thread): the lobby's pointer hidden for fingers, and the game's widgets told when the controls
     * change over (InputMode decides; "src touch", "src pad" or "src mouse": bardroid_mode.lua, bardroid_touch.lua), and
     * again every few seconds while in use. The pad's use starts its ways in the widgets ("src pad": menus hidden until
     * RB, its orders off); "act fingers" ends them.
     */
    private void used(boolean fingers, boolean changed) {
        anyInput = true;
        boolean overlay = fingers ? lobbyOverlay() : overlayLast;
        if (fingers != fingersLast || !cursorSynced || overlay != overlayLast) {   // (the lobby's pointer: hidden for
            // fingers, back for the rest; BAR's lobby over the game the same: an arrow stood where its Lobby button had
            // been tapped and followed each tap on the lobby, dev phone 2026-11-17)
            fingersLast = fingers;
            overlayLast = overlay;
            showCursor(cursorWanted);
        }
        long now = SystemClock.uptimeMillis();
        if (changed) changedOver();
        else if (now - inputSentAt < 5000) return;
        inputSentAt = now;
        send("src " + input.mode());
    }

    private void changedOver() {
        String m = input.mode();
        boolean pad = InputMode.PAD.equals(m);
        if (wasPad && !pad) send("act fingers");
        wasPad = pad;
        if (input.mouse()) letGoForMouse();
        writeInput();
        Log.i("input", "controls: " + (input.mouse() ? "mouse and keyboard" + (input.only() ? " only" : "") : pad ? "gamepad" : "touch"));
        if (onMode != null) onMode.run();
    }

    /** The screen turns upright with the controls: bardroid_mode.lua changes the interface once it has. */
    void turning() { send("turn"); }

    /** Nothing of the touch controls stays behind under the mouse: a gesture, a GRID's button, QUEUE's Shift, INSERT. */
    private void letGoForMouse() {
        if (state != State.IDLE) cancelGesture();
        gliding = false;
        ui.removeCallbacks(fling);
        gridLetGo();
        releaseKeys();
        queueWanted = insertWanted = altWanted = false;
        if (queueHeld) { queueHeld = false; view().sendKeyEvent(0, KeyEvent.KEYCODE_SHIFT_LEFT, false); }
        if (insertHeld) { insertHeld = false; view().sendKeyEvent(0, KeyEvent.KEYCODE_NUMPAD_MULTIPLY, false); }
        if (altHeld) { altHeld = false; view().sendKeyEvent(0, KeyEvent.KEYCODE_ALT_LEFT, false); }
        cursorOnDock = false;
        fingersLast = false;
        firstPerson = false;
        showCursor(true);
    }

    /** The mode for a game that starts later and for bardroid_mode.lua as it loads (whole: a rename). */
    private void writeInput() {
        byte[] line = input.line().getBytes(StandardCharsets.US_ASCII);
        io.post(() -> writeInputFile(inputFile, line));
    }

    static void writeInputFile(File file, byte[] line) {
        File tmp = new File(file.getPath() + ".tmp");
        //noinspection ResultOfMethodCallIgnored
        file.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(line); } catch (IOException e) {
            Log.e("input", "the controls' file", e);
            return;
        }
        if (!tmp.renameTo(file)) Log.e("input", "the controls' file: rename " + tmp);
    }

    /** A real mouse's pointer moved (view pixels), its button or wheel used; UI thread. */
    void mouseMoved(float x, float y) {
        boolean changed = input.mouseMoved(x, y, SystemClock.uptimeMillis());
        if (changed || input.mouse()) used(false, changed);
    }
    void mouseUsed() { used(false, input.mouseUsed()); }
    /** A pen, or a touch that is Termux:X11's (finger gestures off): the pointer shows, the controls stay as they are. */
    void penUsed() { used(false, false); }
    /** A key of a real keyboard. */
    void keyUsed() {
        boolean changed = input.key(SystemClock.uptimeMillis());
        used(fingersLast && !changed, changed);
    }
    /** The gamepad; strong: a button or a stick well pushed. */
    void padUsed(boolean strong) {
        boolean changed = input.pad(strong);
        if (changed || InputMode.PAD.equals(input.mode())) used(false, changed);
    }
    /** Devices came or went (GameActivity). */
    void devices(boolean mouse, boolean maybeMouse, boolean pad) {
        input.devices(mouse, maybeMouse);
        if (!pad && input.padGone()) used(fingersLast, true);
    }

    private long controlsSeen;
    /** "Mouse and keyboard only" switched in BAR's settings (bardroid_mode.lua writes "only 1" or "only 0"). */
    void controlsCheck() {
        if (Prefs.mouseOnly != prefOnly) {   // (the launcher's switch, over a running game)
            prefOnly = Prefs.mouseOnly;
            if (prefOnly != input.only()) setOnly(prefOnly, "the launcher");
        }
        long at = controlsFile.lastModified();
        if (at == 0 || at == controlsSeen) return;
        controlsSeen = at;
        String s = readSmall(controlsFile);
        if (s == null || !s.startsWith("only ")) return;
        boolean only = s.startsWith("only 1");
        if (only == input.only()) return;
        Prefs.mouseOnly = prefOnly = only;
        Prefs.save(activity);
        setOnly(only, "BAR's settings");
    }

    private boolean prefOnly = Prefs.mouseOnly;
    private void setOnly(boolean only, String where) {
        Log.i("input", "mouse and keyboard only: " + (only ? "on" : "off") + " (" + where + ")");
        boolean changed = input.setOnly(only);
        writeInput();
        if (changed) used(false, true);
        else if (onMode != null) onMode.run();
    }

    private boolean offGesture, plainGesture;   // this touch does nothing in the game, or is a plain click
    private long offNoteAt;
    /**
     * The mouse and keyboard have the game: fingers do nothing there, so a palm on the screen opens nothing, and three
     * taps bring the touch controls back. With "Mouse and keyboard only" they never do; with no mouse connected then a
     * finger is a plain left click, so that nobody is locked out of the game's settings.
     */
    private boolean mouseHasIt(MotionEvent e) {
        int a = e.getActionMasked();
        long now = SystemClock.uptimeMillis();
        if (a == MotionEvent.ACTION_DOWN) {
            boolean game = gameWidgetRunning();
            boolean was = input.mouse();
            boolean changed = game ? input.touched(now) : input.touchedLobby(now);
            plainGesture = was && input.only() && !input.mouseThere();
            offGesture = was && (input.mouse() || game);   // (the touch that takes over too: the dock is not there yet)
            if (!offGesture || changed) used(true, changed);
            else if (!plainGesture && now - offNoteAt > 8000) {
                offNoteAt = now;
                android.widget.Toast.makeText(activity, input.only() ? activity.getString(R.string.touch_off_only)
                        : activity.getString(R.string.touch_off_taps, input.tapsLeft()), android.widget.Toast.LENGTH_SHORT).show();
            }
        } else {
            input.touching(now);
        }
        if (!offGesture) return false;
        boolean up = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL;
        if (plainGesture) {
            if (a == MotionEvent.ACTION_DOWN) press(e.getX(), e.getY(), InputStub.BUTTON_LEFT, true);
            else if (up) press(e.getX(), e.getY(), InputStub.BUTTON_LEFT, false);
            else if (a == MotionEvent.ACTION_MOVE) moveCursor(e.getX(), e.getY());
        }
        if (up) offGesture = plainGesture = false;
        return true;
    }

    /**
     * No input yet on a phone without an external mouse or gamepad (GameActivity.onStart): taken as fingers, so the
     * lobby's pointer is hidden from its start (it stood over the lobby until the first touch, dev phone screenshot
     * 2026-11-11). Sent again (cursorSynced off): before the X server's shared state is there the view drops the call.
     * UI thread.
     */
    void assumeFingers() {
        if (anyInput || !InputMode.TOUCH.equals(input.mode())) return;
        fingersLast = true;
        cursorSynced = false;
        showCursor(cursorWanted);
    }

    /** BAR's lobby is over a running game (bardroid_overlay.txt; read at most every 250 ms). UI thread. */
    private boolean lobbyOverlay() {
        long now = SystemClock.uptimeMillis();
        if (now - overlayAt >= 250) {
            overlayAt = now;
            String t = gameWidgetRunning() ? readSmall(overlayFile) : null;
            return t != null && t.trim().equals("1");
        }
        return overlayLast;
    }

    private volatile boolean padOverlay;
    private volatile long padOverlayAt;
    /**
     * BAR's lobby over a running game, for the pad's mode (ControllerBridge's thread, GameActivity's PadMouse.mode; the
     * file read at most every 250 ms, apart from the fingers' lobbyOverlay on the UI thread). Any thread.
     */
    boolean lobbyOverGame() {
        long now = SystemClock.uptimeMillis();
        if (now - padOverlayAt >= 250) {
            padOverlayAt = now;
            String t = gameWidgetRunning() ? readSmall(overlayFile) : null;
            padOverlay = t != null && t.trim().equals("1");
        }
        return padOverlay;
    }

    /** A game's widget answers (it writes the hover file at least once a second); not in the lobby. Any thread. */
    boolean gameWidgetRunning() {
        return System.currentTimeMillis() - hoverFile.lastModified() <= HOVER_STALE_MS;
    }

    /** Appends one line to the touch log (the widget reads complete lines each frame). */
    private void send(String msg) {
        byte[] data = (msg + "\n").getBytes(StandardCharsets.US_ASCII);
        io.post(() -> {
            if (log == null) return;
            try { log.write(data); logBytes += data.length; } catch (IOException e) { Log.e("touch", "touch log", e); }
        });
    }

    /**
     * What is under view pixel (x, y) by the widget's last answer ("x y 0|1|2" in X screen pixels, written when the
     * pointer moves and every second): HOVER_INTERFACE (the game's interface or the minimap), HOVER_SCROLL (one of
     * BAR's windows open) or HOVER_MAP;
     * HOVER_UNKNOWN while it has not answered for that point. Without a widget (the lobby, a game still loading)
     * everything is interface: drags stay mouse drags.
     */
    private int hoverAt(float vx, float vy) {
        // (the dock is the app's own interface, its gaps too, but its minimap hole: the game's answer for a gap between
        // its halves was "map", and with a building waiting a drag starting there nudged it; dev phone 2026-11-12)
        Dock d = dock();
        if (d != null && d.all != null && inside(d.all, toX(vx), toY(vy)) && !(d.map != null && inside(d.map, toX(vx), toY(vy))))
            return HOVER_INTERFACE;
        if (System.currentTimeMillis() - hoverFile.lastModified() > HOVER_STALE_MS) return HOVER_INTERFACE;
        // (BAR's lobby over the game: all of it the lobby's, as with no game. The game's widget answered "map" under the
        // lobby, and a drag on its Replays list panned the camera behind it, the list still; dev phone 2026-11-17.
        // overlayLast is read at the touch's start, source)
        if (overlayLast) return HOVER_INTERFACE;
        byte[] b = new byte[64];
        int n;
        try (FileInputStream in = new FileInputStream(hoverFile)) { n = in.read(b); } catch (IOException e) { return HOVER_UNKNOWN; }
        if (n <= 0) return HOVER_UNKNOWN;
        String[] f = new String(b, 0, n, StandardCharsets.US_ASCII).trim().split(" ");
        if (f.length != 3) return HOVER_UNKNOWN;
        try {
            if (Math.abs(Integer.parseInt(f[0]) - toX(vx)) > 2 || Math.abs(Integer.parseInt(f[1]) - toY(vy)) > 2) return HOVER_UNKNOWN;
            return f[2].equals("0") ? HOVER_MAP : f[2].equals("2") ? HOVER_SCROLL : f[2].equals("3") ? HOVER_TAP : HOVER_INTERFACE;
        } catch (NumberFormatException e) { return HOVER_UNKNOWN; }
    }

    private boolean movedPastSlop(MotionEvent e) {
        for (int i = 0; i < e.getPointerCount(); i++) {
            float[] s = starts.get(e.getPointerId(i));
            if (s != null && Math.hypot(e.getX(i) - s[0], e.getY(i) - s[1]) > slop) return true;
        }
        return false;
    }

    private static float dist(MotionEvent e, int a, int b) {
        return (float) Math.hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b));
    }

    private static double angle(MotionEvent e, int a, int b) {
        return Math.atan2(e.getY(b) - e.getY(a), e.getX(b) - e.getX(a));
    }

    private LorieView view() { return activity.getLorieView(); }

    // View (parent) pixels -> X screen pixels: the LorieView draws the visible part of the X screen into its viewport.
    private float toX(float px) {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        RectF src = v.getInputSourceRect();
        if (vp.width() <= 0) return px;
        return clamp(src.left + (px - v.getLeft() - vp.left) * src.width() / vp.width(), src.left, src.right - 1);
    }

    private float toY(float py) {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        RectF src = v.getInputSourceRect();
        if (vp.height() <= 0) return py;
        return clamp(src.top + (py - v.getTop() - vp.top) * src.height() / vp.height(), src.top, src.bottom - 1);
    }

    /** toY's inverse: an X screen line in view pixels. */
    private float fromY(float y) {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        RectF src = v.getInputSourceRect();
        if (src.height() <= 0) return y;
        return (y - src.top) * vp.height() / src.height() + v.getTop() + vp.top;
    }

    /**
     * A path drawn on into the upright dock (BAR's right drag): its point held at the dock's top edge, so the path and
     * its end stay in sight; released over the dock the order went to ground hidden behind it (2026-11-11). Only over
     * the dock itself: sideways it holds one side of the bottom, and beside it a finger low on the map had its point
     * (a path's, a box's corner, a preset's front, a building's spot) moved up to the dock's top, a line drawn level
     * along the bottom left came out slanting up to it (dev phone, 2026-11-13).
     */
    private float aboveDock(float px, float py) {
        Dock d = dock();
        if (d == null || d.all == null || toY(py) < d.all[1]) return py;
        float x = toX(px);
        if (x < d.all[0] || x > d.all[2]) return py;
        // (unfolded, between the dock's two blocks: the game's own place, as beside the sideways dock)
        if (d.gap != null && inside(d.gap, x, toY(py))) return py;
        // (under the gap, on the groups strip between the blocks: held at the gap's foot, just over the strip; at the
        // dock's top edge it went some 220 pixels above the finger, review 2026-11-15)
        if (d.gap != null && x >= d.gap[0] && x <= d.gap[2] && toY(py) > d.gap[3]) return fromY(d.gap[3] - 1);
        return fromY(d.all[1] - 1);
    }

    /**
     * Where a long press's held right button is, the finger at view y: a hold that began on the dock stays with the
     * finger. Held at the dock's top edge (as a drag from the map onto the dock is) its release moved the pointer
     * there, and the dock read that as a drag on its empty space, which pans: every hold on the dock jumped the camera
     * south (Kailil, 2026-11-12: "when i press and hold any button or anywhere on the bottom ui. It jumps the camera south
     * or down a few meters consistently"; dev phone: 500 to 1300 elmos a hold on the groups row).
     */
    private float rightHoldY(float px, float py) {
        return inDock ? py : aboveDock(px, py);
    }

    private float xPerViewPixel() {
        LorieView v = view();
        Rect vp = v.getInputViewport();
        return vp.width() > 0 ? v.getInputSourceRect().width() / vp.width() : 1;
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
