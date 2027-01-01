package com.underarmcape.bardroid;

/**
 * A first install as one bar and a few plain words, from the service's status ("install content: downloading BAR's game
 * (45%)"): the steps one after another (Installer.STEPS, then BAR's update check), each a share of the bar about as long
 * as it takes. A step that says how far it is fills its share by that, one that does not (Debian's packages) by the time
 * it has taken. Never backwards. Free of Android classes, for its check on the laptop (tools/status-text-test).
 */
final class InstallProgress {
    // {the status's words, its share's start and end in tenths of a percent, seconds it takes about, what the player reads}
    private static final Object[][] PARTS = {
            { "install rootfs: downloading", 5, 40, 15, "Downloading the Linux system" },
            { "install rootfs: extracting", 40, 60, 15, "Unpacking the Linux system" },
            { "install rootfs", 0, 5, 5, "Downloading the Linux system" },
            { "install apt", 60, 190, 120, "Setting up the Linux system" },
            { "install mesa: downloading", 190, 215, 10, "Downloading the graphics driver" },
            { "install mesa", 215, 230, 15, "Setting up the graphics driver" },
            { "install engine: downloading", 230, 250, 10, "Downloading the engine" },
            { "install engine", 250, 260, 10, "Setting up the engine" },
            { "install import", 260, 262, 30, "Copying BAR's files" },
            { "install content: downloading BAR's game", 265, 850, 480, "Downloading BAR's game" },
            { "install content: downloading BAR's lobby", 850, 880, 30, "Downloading BAR's lobby" },
            { "install content: downloading the map", 880, 950, 40, "Downloading the first map" },
            { "install content", 262, 265, 10, "Downloading BAR's game" },
            { "install files", 950, 965, 5, "Almost done" },
            { "install done", 965, 970, 5, "Almost done" },
            { "update:", 970, 995, 30, "Checking for BAR updates" },
    };
    private static final java.util.regex.Pattern PERCENT = java.util.regex.Pattern.compile("\\((\\d{1,3})%\\)$");
    private static final java.util.regex.Pattern SIZES = java.util.regex.Pattern.compile(
            "([\\d.]+) (B|KB|MB|GB) / ([\\d.]+) (B|KB|MB|GB)");

    private int part = -1;
    private long since;
    private int at;            // tenths of a percent
    private String words = "Getting ready", sizes = "";

    /** The status is a first install's (also the update check at its end). */
    static boolean installing(String status) {
        return status != null && (status.equals("installing") || status.startsWith("update:")
                || status.startsWith("install ") && !status.startsWith("install failed") && !status.startsWith("install stopped"));
    }

    /** The service's status now (ms: a clock that only goes forward). */
    void update(String status, long ms) {
        int p = -1;
        for (int i = 0; i < PARTS.length && p < 0; i++) if (status != null && status.startsWith((String) PARTS[i][0])) p = i;
        if (p < 0) return;
        if (p != part) { part = p; since = ms; }
        int from = (Integer) PARTS[p][1], to = (Integer) PARTS[p][2];
        words = (String) PARTS[p][4];
        double done = fraction(status);
        // (by the time: half of the share after the seconds it takes about, slower from there, never its end)
        double s = Math.max(0, ms - since) / 1000.0, about = (Integer) PARTS[p][3];
        if (done < 0) done = s / (s + about);
        at = Math.max(at, (int) Math.round(from + (to - from) * Math.min(1, done)));
    }

    /** How far the part itself is, 0 to 1, or -1 where its status does not say. */
    private double fraction(String status) {
        java.util.regex.Matcher m = SIZES.matcher(status);
        if (m.find()) {
            double done = bytes(m.group(1), m.group(2)), total = bytes(m.group(3), m.group(4));
            sizes = m.group(1) + (m.group(2).equals(m.group(4)) ? "" : " " + m.group(2)) + " of " + m.group(3) + " " + m.group(4);
            return total > 0 ? done / total : -1;
        }
        sizes = "";
        // (only the content step's percent is its own: the others' is the step's number of all of them)
        if (!status.startsWith("install content: downloading")) return -1;
        m = PERCENT.matcher(status);
        return m.find() ? Integer.parseInt(m.group(1)) / 100.0 : -1;
    }

    private static double bytes(String n, String unit) {
        try {
            double v = Double.parseDouble(n);
            return v * (unit.equals("GB") ? 1 << 30 : unit.equals("MB") ? 1 << 20 : unit.equals("KB") ? 1 << 10 : 1);
        } catch (NumberFormatException e) { return 0; }
    }

    /** The bar, in tenths of a percent. */
    int tenths() { return at; }
    String percent() { return at / 10 + "%"; }
    /** "Downloading the engine, 12.3 of 48.0 MB". */
    String words() { return sizes.isEmpty() ? words : words + ", " + sizes; }
}
