package app.glassdock;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Every decision that needs no Android class, so plain JVM tests can cover it. */
final class Logic {
    static final int MAX_DOCK = 12, MAX_WIDGETS = 14;
    static final int AUTO = 0, LIGHT = 1, DARK = 2;

    private Logic() {
    }

    /** Reads a saved comma list, dropping blanks, repeats and names that are not in {@code known}. */
    static List<String> parse(String saved, Collection<String> known, int max) {
        List<String> out = new ArrayList<>();
        if (saved == null) return out;
        for (String s : saved.split(",")) {
            String name = s.trim();
            if (!name.isEmpty() && known.contains(name) && !out.contains(name) && out.size() < max) out.add(name);
        }
        return out;
    }

    /** Adds or removes one entry; a full list is returned unchanged. */
    static List<String> toggle(List<String> list, String name, int max) {
        List<String> out = new ArrayList<>(list);
        if (!out.remove(name) && out.size() < max) out.add(name);
        return out;
    }

    static boolean dark(int look, int hour) {
        return look == DARK || look != LIGHT && (hour < 7 || hour >= 18);
    }

    static int clamp(int v, int low, int high) {
        return Math.max(low, Math.min(Math.max(low, high), v));
    }

    /** The next focused tile of a grid, or -1 when Up leaves it. */
    static int grid(int at, int dx, int dy, int cols, int count) {
        if (count <= 0) return dy < 0 ? -1 : 0;
        at = clamp(at, 0, count - 1);
        int next = at + dx + dy * cols;
        if (dy < 0 && next < 0) return -1;
        if (dy > 0 && next >= count) return at / cols < (count - 1) / cols ? count - 1 : at;
        return next < 0 || next >= count ? at : next;
    }

    /** Left, top and size of widget {@code i}: one row up to four, then two rows of four, five, six or seven. */
    static float[] widget(int i, int count) {
        int rows = count <= 4 ? 1 : 2, cols = rows == 1 ? count : Math.max(4, (count + 1) / 2);
        float gap = count <= 4 ? 40 : 28, size = Math.min(rows == 1 ? 400 : 340, (1800 - (cols - 1) * gap) / cols);
        int row = i / cols, inRow = Math.min(cols, count - row * cols);
        float left = (1920 - inRow * size - (inRow - 1) * gap) / 2f + (i % cols) * (size + gap);
        float top = 462 - (rows * size + (rows - 1) * gap) / 2f + row * (size + gap);
        return new float[]{left, top, size};
    }

    /** Whether a window belongs to another home screen that GlassDock should replace. */
    static boolean replaces(String pkg, String cls, Collection<String> homes) {
        return pkg != null && cls != null && homes.contains(pkg + "/" + cls);
    }

    /** Setup and settings fallbacks also declare HOME. The TV needs them, so they are left alone. */
    static boolean replaceable(String pkg, String self) {
        return !pkg.equals(self) && !pkg.contains("setupwraith") && !pkg.contains("settings")
                && !pkg.contains("provision");
    }

    /** Adds the helper to Android's colon-separated list of enabled services, keeping everybody else's. */
    static String enable(String list, String helper) {
        String others = disable(list, helper);
        return others.isEmpty() ? helper : others + ":" + helper;
    }

    static String disable(String list, String helper) {
        StringBuilder out = new StringBuilder();
        if (list == null || list.equals("null")) return "";
        for (String s : list.split(":")) {
            if (s.isEmpty() || s.equals(helper)) continue;
            if (out.length() > 0) out.append(':');
            out.append(s);
        }
        return out.toString();
    }

    /** Age of the moon in days, 0 to 29.53, from a known new moon (6 January 2000, 18:14 UTC). */
    static double moonAge(long millis) {
        double days = (millis - 947182440000L) / 86400000.0, month = 29.530588853;
        return ((days % month) + month) % month;
    }

    static String moonName(double age) {
        String[] names = {"New moon", "Waxing crescent", "First quarter", "Waxing gibbous", "Full moon",
                "Waning gibbous", "Last quarter", "Waning crescent"};
        return names[(int) Math.floor(age / 29.530588853 * 8 + 0.5) % 8];
    }

    /** How far from the centre a tick of the clock face ends: on a rounded square, not on a circle. */
    static float tick(double angle) {
        double x = Math.abs(Math.sin(angle)), y = Math.abs(Math.cos(angle));
        return (float) (178 / Math.pow(Math.pow(x, 4.5) + Math.pow(y, 4.5), 1 / 4.5));
    }

    /** The largest power of two by which a picture can shrink while it still covers the screen. */
    static int sample(int width, int height, int needWidth, int needHeight) {
        int n = 1;
        while (width / (n * 2) >= needWidth && height / (n * 2) >= needHeight) n *= 2;
        // A long, narrow picture never gets there; keep it below about 16 million points.
        while ((long) (width / n) * (height / n) > 16_000_000L) n *= 2;
        return n;
    }

    static int mix(int a, int b, float t) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int x = a >>> shift & 255, y = b >>> shift & 255;
            out |= Math.round(x + (y - x) * t) << shift;
        }
        return out;
    }

    /** Stops a redirect loop: at most five in three seconds, then ten seconds of peace. */
    static final class Brake {
        private final long[] last = new long[5];
        private int at;
        private long until;

        boolean allow(long now) {
            if (now < until) return false;
            if (last[at] != 0 && now - last[at] < 3000) {
                until = now + 10000;
                java.util.Arrays.fill(last, 0);
                return false;
            }
            last[at] = now;
            at = (at + 1) % last.length;
            return true;
        }
    }
}
