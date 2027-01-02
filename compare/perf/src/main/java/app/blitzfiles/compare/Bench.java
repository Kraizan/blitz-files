package app.blitzfiles.compare;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Times one run of one test on one app. Results leave as instrumentation status lines. Nothing
 * read from the screen is ever reported: failure reasons are fixed strings and package names.
 */
public class Bench extends Instrumentation {
    private static final String BENCH = "/storage/emulated/0/BlitzBench";
    private static final String WORDS = "invoice|Statement|holiday|report|ticket|Notes|scan|receipt|project|photo";
    // The first row already matches, so a timed check reads only the first three of the list's
    // children (My Files' list starts with a sorting header).
    private static final Want FLAT_ROWS = Want.rows("Folder \\d+|file_\\d+\\.\\w+", 3);
    private static final Want TREE_FILES =
            Want.rows("(" + WORDS + ")_\\d+\\.(pdf|jpg|txt|docx|mp4)", 3);

    /** How long after the text is set the app is left alone. Far above any time seen. */
    private static final long WINDOW_MS = 3_000;
    /** How much longer a missing row is waited for, to tell late from absent. */
    private static final long LATE_MS = 7_000;

    /** A run that cannot go on. */
    private static final class Failed extends RuntimeException {
        Failed(String reason) {
            super(reason);
        }
    }

    /** Something only the phone's owner should answer: stop, do not tap. */
    private static final class Blocked extends RuntimeException {
        Blocked(String reason) {
            super(reason);
        }
    }

    /** Set by accessibility events: the root held by {@link #await} may be a dead window's. */
    private volatile boolean windowChanged;
    private Bundle args;
    private UiAutomation ua;
    private Target app;
    /** The list that rows are looked for in: the folder's, then the search results'. */
    private String listId;
    private String test;
    private long timeoutNs;
    /** The sample being measured, so that a failure is filed under the right name. */
    private String sample;
    /** Rows in the result list when the wanted one is not; -1 while that has not happened. */
    private int rowsShown = -1;

    @Override
    public void onCreate(Bundle a) {
        args = a;
        start();
    }

    @Override
    public void onStart() {
        PowerManager.WakeLock lock = null;
        try {
            test = args.getString("test");
            sample = test;
            app = Target.of(args.getString("app"));
            listId = app.listId;
            timeoutNs = Long.parseLong(args.getString("timeout", "30")) * 1_000_000_000L;
            ua = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = ua.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            ua.setServiceInfo(info);
            ua.setOnAccessibilityEventListener(event -> {
                if ((event.getEventType() & (AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                        | AccessibilityEvent.TYPE_WINDOWS_CHANGED)) != 0) windowChanged = true;
            });
            PowerManager power = getContext().getSystemService(PowerManager.class);
            if (!power.isInteractive()) throw new Blocked("screen is off");
            if (getContext().getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                throw new Blocked("screen is locked");
            }
            // The phone's own screen timeout is short and settings are left alone.
            if ("hold".equals(test)) {
                // Keeps a dimmed screen awake while run.sh waits for the battery to cool.
                lock = power.newWakeLock(
                        PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, "compare:hold");
                lock.acquire(60_000);
                SystemClock.sleep(20_000);
            } else {
                lock = power.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, "compare:run");
                lock.acquire(300_000);
                run(args.getString("expect"), Integer.parseInt(args.getString("run", "1")));
            }
        } catch (Blocked e) {
            fail("BLOCKED " + e.getMessage());
            // Closes the app without answering whatever it asked.
            try {
                if (app != null) shell("am force-stop --user 0 " + app.pkg);
            } catch (IOException ignored) {
            }
        } catch (Failed e) {
            fail(e.getMessage());
        } catch (Throwable e) {
            fail("error " + e.getClass().getSimpleName());
        } finally {
            if (ua != null) ua.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
            if (lock != null) lock.release();
        }
        finish(0, new Bundle());
    }

    private void run(String expect, int run) throws IOException {
        switch (test) {
            case "coldStart":
                coldStart(expect);
                break;
            case "openFolder10k":
                openFolder("flat10k", new String[0], FLAT_ROWS, expect, true);
                break;
            case "openFolder50":
                openFolder("invoice_0", new String[] {"tree", "group_0", "set_0"}, TREE_FILES, expect, false);
                break;
            case "searchFolder":
            case "searchFile":
                search(expect != null ? expect : args.getString("name"));
                break;
            case "scroll":
                scroll();
                break;
            default:
                throw new Failed("unknown test");
        }
    }

    // Tests

    private void coldStart(String expect) throws IOException {
        Want want = expect != null ? Want.label(expect) : app.ready;
        kill();
        SystemClock.sleep(1000);
        requireAbsent(want);
        long t0 = SystemClock.elapsedRealtimeNanos();
        try (InputStream am = stream(launchCommand())) {
            long[] hit = await(want, t0);
            String out = read(am);
            Matcher m = Pattern.compile("TotalTime: (\\d+)").matcher(out);
            if (hit == null) timedOut();
            if (!m.find() || !out.contains("LaunchState: COLD")) throw new Failed("not a cold launch");
            Bundle b = timing(hit);
            // am times the first activity shown. If that is not the app's own, it is not its time.
            if (out.contains("Activity: " + app.pkg + "/")) b.putString("total_time_ms", m.group(1));
            report(b);
        }
    }

    private void openFolder(String folder, String[] parents, Want rows, String expect, boolean again)
            throws IOException {
        Want want = expect != null ? Want.row(expect) : rows;
        openBench(parents);
        timeTap(folder, want);
        if (!again) return;
        sample = test + "_revisit";
        ua.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        appear(Want.row(folder));
        SystemClock.sleep(1000);
        timeTap(folder, want);
    }

    private void timeTap(String folder, Want want) {
        Rect r = bounds(appear(Want.row(folder)));
        requireAbsent(want);
        requireInFront();
        long t0 = Input.tap(ua, r.centerX(), r.centerY());
        if (t0 < 0) throw new Failed("tap refused");
        long[] hit = await(want, t0);
        if (hit == null) timedOut();
        report(timing(hit));
    }

    /**
     * Timed from the screen, not through accessibility: the screen is recorded, the text is set,
     * and nothing is asked of the app for {@link #WINDOW_MS}. Then the row is looked up once, for
     * its rectangle, and the Mac finds the frame it first looked like that in.
     */
    private void search(String name) throws IOException {
        if (name == null) throw new Failed("no name to search for");
        launch();
        tap(appear(app.search));
        AccessibilityNodeInfo field = null;
        for (long end = SystemClock.uptimeMillis() + 10_000; field == null; ) {
            AccessibilityNodeInfo root = root();
            AccessibilityNodeInfo focus = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus != null && focus.isEditable()) field = focus;
            else if (SystemClock.uptimeMillis() > end) wrongScreen("no search field");
        }
        // Lets the keyboard finish and the app load whatever it searches.
        SystemClock.sleep(1500);
        listId = app.searchListId;
        Want want = Want.row(name);
        requireAbsent(want);
        requireInFront();
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, name);
        Recording recording = Recording.start(ua);
        if (recording == null) throw new Failed("screenrecord did not start, or one is already running");
        boolean stopped = false;
        try {
            long t0 = SystemClock.elapsedRealtimeNanos();
            if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) {
                throw new Failed("set text refused");
            }
            SystemClock.sleep(WINDOW_MS);
            long looked = SystemClock.elapsedRealtimeNanos();
            AccessibilityNodeInfo root = root();
            AccessibilityNodeInfo row = root == null ? null : want.wholeRow(ua, root, listId);
            Rect r = row == null ? null : aboveKeyboard(bounds(row));
            recording.stop();
            stopped = true;
            if (row == null) notFound(want);
            Display display = getContext().getSystemService(DisplayManager.class)
                    .getDisplay(Display.DEFAULT_DISPLAY);
            DisplayMetrics screen = new DisplayMetrics();
            display.getRealMetrics(screen);
            if (!r.intersect(0, 0, screen.widthPixels, screen.heightPixels)) {
                throw new Failed("row is off the screen");
            }
            Bundle b = new Bundle();
            b.putString("t0_ns", Long.toString(t0));
            b.putString("looked_ns", Long.toString(looked));
            b.putString("rect", r.left + "," + r.top + "," + r.width() + "," + r.height());
            b.putString("screen", screen.widthPixels + "x" + screen.heightPixels);
            b.putString("hz", Float.toString(display.getRefreshRate()));
            report(b);
        } finally {
            if (!stopped) recording.stop();
        }
    }

    /** The part of a row that the keyboard does not cover. */
    private Rect aboveKeyboard(Rect row) {
        int height = row.height();
        for (AccessibilityWindowInfo w : ua.getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            Rect keys = new Rect();
            w.getBoundsInScreen(keys);
            if (keys.top < row.bottom && keys.bottom > row.top) row.bottom = Math.max(row.top, keys.top);
        }
        if (row.height() * 2 < height) throw new Failed("row is behind the keyboard");
        return row;
    }

    /**
     * Makes "not found" a statement: waits on, with no clock, to tell a late row from an absent
     * one, and counts (never reads) what the result list shows instead.
     */
    private void notFound(Want want) {
        boolean late = false;
        for (long end = SystemClock.uptimeMillis() + LATE_MS; !late && SystemClock.uptimeMillis() < end; ) {
            SystemClock.sleep(500);
            AccessibilityNodeInfo root = root();
            late = root != null && find(want, root) != null;
        }
        if (late) throw new Failed("row appeared only after the recording window");
        AccessibilityNodeInfo root = root();
        if (root == null) wrongScreen("app not in front");
        int rows = 0;
        boolean list = false;
        for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId(listId)) {
            list = true;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null && child.isVisibleToUser()) rows++;
            }
        }
        rowsShown = list ? rows : 0;
        throw new Failed("row not found " + (WINDOW_MS + LATE_MS) / 1000 + " s after the input: "
                + (rows == 0 ? "empty result" : "other rows shown"));
    }

    private void scroll() throws IOException {
        openBench(new String[0]);
        tap(appear(Want.row("flat10k")));
        appear(FLAT_ROWS);
        SystemClock.sleep(1500);
        String first = appear(FLAT_ROWS).getText().toString();
        int width = getContext().getResources().getDisplayMetrics().widthPixels;
        Rect screen = new Rect();
        root().getBoundsInScreen(screen);
        float x = width / 2f;
        shell("dumpsys gfxinfo " + app.pkg + " reset");
        for (int i = 0; i < 6; i++) {
            requireInFront();
            if (!Input.swipe(ua, x, screen.bottom * 0.80f, screen.bottom * 0.30f, 120)) {
                throw new Failed("swipe refused");
            }
            SystemClock.sleep(500);
        }
        String out = shell("dumpsys gfxinfo " + app.pkg);
        AccessibilityNodeInfo root = root();
        if (root == null || find(FLAT_ROWS, root) == null) wrongScreen("flat10k rows gone after scrolling");
        if (find(Want.row(first), root) != null) throw new Failed("list did not scroll");
        Bundle b = new Bundle();
        b.putString("frames", field(out, "Total frames rendered: (\\d+)"));
        b.putString("janky_pct", field(out, "Janky frames: \\d+ \\(([\\d.]+)%\\)"));
        for (String p : new String[] {"50", "90", "95", "99"}) {
            b.putString("p" + p + "_ms", field(out, "\\n\\s*" + p + "th percentile: (\\d+)ms"));
        }
        report(b);
    }

    private static String field(String out, String regex) {
        Matcher m = Pattern.compile(regex).matcher(out);
        if (!m.find()) throw new Failed("gfxinfo not understood");
        return m.group(1);
    }

    // Navigation

    private String launchCommand() {
        return "am start -W --user 0 -f 0x10008000 -a android.intent.action.MAIN"
                + " -c android.intent.category.LAUNCHER -n " + app.component;
    }

    private void kill() throws IOException {
        shell("am force-stop --user 0 " + app.pkg);
    }

    /** A fresh process, on its first screen and settled. */
    private void launch() throws IOException {
        kill();
        shell(launchCommand());
        appear(app.ready);
        holdFocus();
    }

    /**
     * Waits until the app has stayed in front for a second. Files by Google puts a permission
     * activity up for a moment on every launch, which closes itself; one still there after five
     * seconds is for the phone's owner.
     */
    private void holdFocus() {
        long end = SystemClock.uptimeMillis() + 5_000;
        for (long since = 0; SystemClock.uptimeMillis() < end; SystemClock.sleep(50)) {
            if (root() == null) since = 0;
            else if (since == 0) since = SystemClock.uptimeMillis();
            else if (SystemClock.uptimeMillis() - since >= 1_000) return;
        }
        wrongScreen("the app did not keep focus");
    }

    /** A fresh process showing BlitzBench, or a folder below it. */
    private void openBench(String[] below) throws IOException {
        if (app.pkg.equals("com.sec.android.app.myfiles")) {
            // My Files opens a path directly.
            kill();
            String path = BENCH;
            for (String part : below) path += "/" + part;
            shell("am start -W --user 0 -f 0x10008000 -a samsung.myfiles.intent.action.LAUNCH_MY_FILES"
                    + " --es samsung.myfiles.intent.extra.START_PATH " + path + " -n " + app.component);
        } else {
            launch();
            if (app.pkg.equals("app.blitzfiles")) {
                tap(swipeTo(Want.viewId("app.blitzfiles:id/home_storage")));
            } else {
                tap(swipeTo(Want.label("Internal storage")));
            }
            tapRow("BlitzBench");
            for (String part : below) tapRow(part);
        }
        SystemClock.sleep(1000);
    }

    /** Swipes the screen up until the wanted node is on it. */
    private AccessibilityNodeInfo swipeTo(Want want) {
        Rect screen = new Rect();
        for (int i = 0; i < 6; i++) {
            AccessibilityNodeInfo root = root();
            if (root == null) wrongScreen("navigation: app not in front");
            AccessibilityNodeInfo n = find(want, root);
            root.getBoundsInScreen(screen);
            // Not one that is only just showing at the bottom edge.
            if (n != null && bounds(n).centerY() < screen.bottom * 0.9f) return n;
            Input.swipe(ua, screen.exactCenterX(), screen.bottom * 0.8f, screen.bottom * 0.45f, 300);
            SystemClock.sleep(700);
        }
        wrongScreen("navigation: home entry not found");
        return null;
    }

    /** Taps a row once the list has stopped moving, so that the touch cannot land on another. */
    private void tapRow(String name) {
        Rect seen = bounds(scrollTo(name));
        for (int i = 0; i < 10; i++) {
            SystemClock.sleep(700);
            AccessibilityNodeInfo row = scrollTo(name);
            if (bounds(row).equals(seen)) {
                tap(row);
                return;
            }
            seen = bounds(row);
        }
        wrongScreen("navigation: the list did not settle");
    }

    private AccessibilityNodeInfo scrollTo(String name) {
        Want want = Want.row(name);
        for (int i = 0; i < 30; i++) {
            // A listing is given time to arrive before it is scrolled, or the row is passed by.
            for (long end = SystemClock.uptimeMillis() + 2_000; SystemClock.uptimeMillis() < end; ) {
                SystemClock.sleep(150);
                AccessibilityNodeInfo root = root();
                AccessibilityNodeInfo n = root == null ? null : find(want, root);
                if (n != null) return n;
            }
            AccessibilityNodeInfo root = root();
            if (root == null) continue;
            for (AccessibilityNodeInfo list : root.findAccessibilityNodeInfosByViewId(app.listId)) {
                list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            }
        }
        wrongScreen("navigation: " + name + " not found");
        return null;
    }

    private static Rect bounds(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r;
    }

    private AccessibilityNodeInfo find(Want want, AccessibilityNodeInfo root) {
        return want.find(ua, root, listId);
    }

    /** No touch is ever sent to anything but the app under test. */
    private void requireInFront() {
        if (root() == null) wrongScreen("app not in front");
    }

    private void tap(AccessibilityNodeInfo n) {
        requireInFront();
        Rect r = bounds(n);
        if (Input.tap(ua, r.centerX(), r.centerY()) < 0) throw new Failed("tap refused");
    }

    // Watching the screen

    private AccessibilityNodeInfo activeRoot() {
        for (AccessibilityWindowInfo w : ua.getWindows()) {
            // No prefetching: it would have the app serialise nodes that are not asked for.
            if (w.isActive()) return w.getRoot(0);
        }
        return null;
    }

    /** The active window's root, if it belongs to the app under test. */
    private AccessibilityNodeInfo root() {
        AccessibilityNodeInfo root = activeRoot();
        return root != null && app.pkg.contentEquals(root.getPackageName()) ? root : null;
    }

    /**
     * Checks back to back, never sleeping, until the text shows. A check is one find call into the
     * app: the root is kept until an accessibility event says the window changed (or for 100 ms,
     * in case none does). Returns {time since t0, gap}, where gap runs from the start of the last
     * check that missed (or t0) to the end of the one that hit: the text appeared somewhere inside
     * it. The third value is the median length of the checks that missed, 0 if none did: what a
     * check costs when the app is free to answer. Null on timeout.
     */
    private long[] await(Want want, long t0) {
        long lastMiss = t0;
        AccessibilityNodeInfo root = null;
        long rootAt = 0;
        ArrayList<Long> misses = new ArrayList<>();
        while (true) {
            long started = SystemClock.elapsedRealtimeNanos();
            if (root == null || windowChanged || started - rootAt > 100_000_000L) {
                windowChanged = false;
                root = root();
                rootAt = started;
            }
            boolean found = root != null && find(want, root) != null;
            long ended = SystemClock.elapsedRealtimeNanos();
            if (found) {
                Collections.sort(misses);
                long typical = misses.isEmpty() ? 0 : misses.get(misses.size() / 2);
                return new long[] {ended - t0, ended - lastMiss, typical};
            }
            if (ended - t0 > timeoutNs) return null;
            lastMiss = started;
            misses.add(ended - started);
        }
    }

    /** Untimed waiting while navigating. */
    private AccessibilityNodeInfo appear(Want want) {
        for (long end = SystemClock.uptimeMillis() + 20_000; SystemClock.uptimeMillis() < end; ) {
            AccessibilityNodeInfo root = root();
            AccessibilityNodeInfo n = root == null ? null : find(want, root);
            if (n != null) return n;
            SystemClock.sleep(50);
        }
        wrongScreen("navigation: expected screen did not appear");
        return null;
    }

    private void requireAbsent(Want want) {
        AccessibilityNodeInfo root = root();
        if (root != null && find(want, root) != null) throw new Failed("expected text present before input");
    }

    private void timedOut() {
        wrongScreen("timeout");
    }

    /** Fails the run, or blocks the app if something is in the way that needs its owner. */
    private void wrongScreen(String reason) {
        AccessibilityNodeInfo top = activeRoot();
        String pkg = top == null ? "none" : String.valueOf(top.getPackageName());
        if (pkg.contains("permissioncontroller")) throw new Blocked("permission dialog (" + pkg + ")");
        if (top != null && !top.findAccessibilityNodeInfosByViewId("android:id/alertTitle").isEmpty()) {
            throw new Blocked("dialog (" + pkg + ")");
        }
        if (getContext().getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            throw new Blocked("screen is locked");
        }
        throw new Failed(pkg.equals(app.pkg) ? reason : reason + " (in front: " + pkg + ")");
    }

    // Plumbing

    private InputStream stream(String command) {
        return new ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(command));
    }

    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toString("UTF-8");
    }

    private String shell(String command) throws IOException {
        try (InputStream in = stream(command)) {
            return read(in);
        }
    }

    private static Bundle timing(long[] hit) {
        Bundle b = new Bundle();
        b.putString("ms", String.format(java.util.Locale.ROOT, "%.1f", hit[0] / 1e6));
        b.putString("gap_ms", String.format(java.util.Locale.ROOT, "%.1f", hit[1] / 1e6));
        if (hit[2] > 0) b.putString("check_ms", String.format(java.util.Locale.ROOT, "%.1f", hit[2] / 1e6));
        return b;
    }

    private void report(Bundle b) {
        b.putString("sample", sample);
        b.putString("ok", "1");
        sendStatus(0, b);
    }

    private void fail(String reason) {
        Bundle b = new Bundle();
        b.putString("sample", sample);
        b.putString("ok", "0");
        b.putString("reason", reason);
        if (rowsShown >= 0) b.putString("rows_shown", Integer.toString(rowsShown));
        sendStatus(0, b);
    }
}
