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

    /** The setting of a coloured button, or null for any other. The numbers are those of Android's KeyEvent. */
    static String colour(int code) {
        return code == 183 ? "key_red" : code == 184 ? "key_green" : code == 185 ? "key_yellow" : code == 186 ? "key_blue" : null;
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

    /** The same beside a Dock that stands at the left (1) or the right (2): a little smaller and moved away from it. */
    static float[] widget(int i, int count, int side) {
        float[] at = widget(i, count);
        if (side == 0) return at;
        float k = 0.88f, x = side == 1 ? 1920 * (1 - k) - 14 : 14;
        return new float[]{x + at[0] * k, 560 + (at[1] - 462) * k, at[2] * k};
    }

    /**
     * The same in one of nine places: 0 the centre, then clockwise from the top left. At the left and the right the
     * widgets stand in columns instead of rows. {@code scale} makes them smaller.
     */
    static float[] widget(int i, int count, int side, int place, float scale) {
        if (place == 0) {
            float[] at = widget(i, count, side);
            float x = side == 0 ? 960 : side == 1 ? 1920 * 0.56f - 14 : 14 + 1920 * 0.44f, y = side == 0 ? 462 : 560;
            return new float[]{x + (at[0] - x) * scale, y + (at[1] - y) * scale, at[2] * scale};
        }
        int across = place == 1 || place == 7 || place == 8 ? 0 : place == 2 || place == 6 ? 1 : 2;
        int down = place <= 3 ? 0 : place == 4 || place == 8 ? 1 : 2;
        int cols = across != 1 ? count <= 2 ? 1 : count <= 6 ? 2 : count <= 9 ? 3 : 4
                : count <= 4 ? count : Math.max(4, (count + 1) / 2);
        int rows = (count + cols - 1) / cols;
        float left = side == 1 ? 250 : 60, right = side == 2 ? 1670 : 1860, top = 92, bottom = side == 0 ? 790 : 1040;
        float gap = 28, size = Math.min(400 * scale, Math.min((right - left - (cols - 1) * gap) / cols,
                (bottom - top - (rows - 1) * gap) / rows));
        int row = i / cols, inRow = Math.min(cols, count - row * cols);
        float wide = inRow * size + (inRow - 1) * gap, high = rows * size + (rows - 1) * gap;
        return new float[]{left + (right - left - wide) * across / 2 + i % cols * (size + gap),
                top + (bottom - top - high) * down / 2 + row * (size + gap), size};
    }

    /** The size of the Dock's parts, as wished or as much smaller as {@code n} magnified icons need to fit. */
    static float dockScale(float wish, int n, float mag, int side) {
        return dockScale(wish, n, mag, side, 1);
    }

    /** {@code splits}: how many lines stand between its parts. */
    static float dockScale(float wish, int n, float mag, int side, int splits) {
        float length = n * 108 + 26 * splits + 44 + 92 * mag * 2.32f;
        return Math.min(wish, (side == 0 ? 1880 : 990) / length);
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

    /** How well a search fits a name: 0 the name starts with it, 1 its words do, 2 it occurs inside, -1 not at all. */
    static int rank(String name, String query) {
        String n = name.toLowerCase(java.util.Locale.ROOT), q = query.trim().toLowerCase(java.util.Locale.ROOT);
        if (n.startsWith(q)) return 0;
        boolean words = true;
        for (String part : q.split("\\s+")) words &= (" " + n).contains(" " + part);
        return words ? 1 : n.contains(q) ? 2 : -1;
    }

    /** The answer to a sum such as "12*7" or "(3+4)/2", or null when the text is no complete sum. */
    static String sum(String text) {
        String s = text.replace(" ", "").replace('\u00d7', '*').replace('x', '*').replace('\u00f7', '/')
                .replace('\u2212', '-').replace(',', '.');
        if (!s.matches("[-0-9.+*/()%]+") || !s.matches(".*[0-9)%][-+*/%].*")) return null;
        int[] at = {0};
        double v = terms(s, at);
        if (at[0] != s.length() || Double.isNaN(v) || Double.isInfinite(v) || Math.abs(v) >= 1e15) return null;
        return new java.math.BigDecimal(v).round(new java.math.MathContext(12)).stripTrailingZeros().toPlainString();
    }

    private static double terms(String s, int[] at) {
        double v = factors(s, at);
        while (at[0] < s.length() && (s.charAt(at[0]) == '+' || s.charAt(at[0]) == '-')) {
            boolean plus = s.charAt(at[0]++) == '+';
            double next = factors(s, at);
            v = plus ? v + next : v - next;
        }
        return v;
    }

    private static double factors(String s, int[] at) {
        double v = number(s, at);
        while (at[0] < s.length() && (s.charAt(at[0]) == '*' || s.charAt(at[0]) == '/')) {
            boolean times = s.charAt(at[0]++) == '*';
            double next = number(s, at);
            v = times ? v * next : v / next;
        }
        return v;
    }

    /** NaN stands for "not a number here"; it makes the whole sum invalid. */
    private static double number(String s, int[] at) {
        if (at[0] >= s.length()) return Double.NaN;
        double v;
        char c = s.charAt(at[0]);
        if (c == '-') {
            at[0]++;
            return -number(s, at);
        }
        if (c == '(') {
            at[0]++;
            v = terms(s, at);
            if (at[0] >= s.length() || s.charAt(at[0]++) != ')') return Double.NaN;
        } else {
            int from = at[0];
            while (at[0] < s.length() && (Character.isDigit(s.charAt(at[0])) || s.charAt(at[0]) == '.')) at[0]++;
            try {
                v = Double.parseDouble(s.substring(from, at[0]));
            } catch (NumberFormatException e) {
                return Double.NaN;
            }
        }
        while (at[0] < s.length() && s.charAt(at[0]) == '%') {
            at[0]++;
            v /= 100;
        }
        return v;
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
