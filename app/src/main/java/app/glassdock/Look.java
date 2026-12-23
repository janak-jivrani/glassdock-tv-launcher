package app.glassdock;

import android.content.SharedPreferences;

/** The accent colour of everything that is selected, how clear the glass is, and what makes the screen easier to see. */
final class Look {
    static final String[] NAMES = {"Blue", "Purple", "Pink", "Red", "Orange", "Yellow", "Green", "Graphite"};
    static final int[] COLOURS = {0xFF0A84FF, 0xFFA550A7, 0xFFF74F9E, 0xFFFF453A, 0xFFF7821B, 0xFFFFC600, 0xFF34A853,
            0xFF7D7D83};
    /** Steps of the glass from clear to tinted; the middle one is the usual look. */
    static final int GLASS = 4;
    private static final float[] TEXT = {1, 1.08f, 1.16f};
    static int accent = COLOURS[0];
    /** The colour of text on the accent. */
    static int ink = 0xFFFFFFFF;

    /** How app icons look, one of the numbers in IconStyle. */
    static int icons;

    static int glass = GLASS / 2;
    static boolean solid, contrast, still;   // no see-through panes; stronger lines and text; no movement
    static float text = 1;
    /** The colour of folders, or 0 for plain glass. */
    static int folder;

    private Look() {
    }

    static void load(SharedPreferences prefs) {
        accent = COLOURS[Logic.clamp(prefs.getInt("accent", 0), 0, COLOURS.length - 1)];
        ink = inkOn(accent);
        icons = Logic.clamp(prefs.getInt("icon_style", 0), 0, IconStyle.NAMES.length - 1);
        glass = Logic.clamp(prefs.getInt("glass", GLASS / 2), 0, GLASS);
        solid = prefs.getInt("solid", 0) == 1;
        contrast = prefs.getInt("contrast", 0) == 1;
        still = prefs.getInt("still", 0) == 1;
        text = TEXT[Logic.clamp(prefs.getInt("text_size", 0), 0, TEXT.length - 1)];
        int f = Logic.clamp(prefs.getInt("folder_colour", 0), 0, COLOURS.length);
        folder = f == 0 ? 0 : COLOURS[f - 1];
    }

    /** Dark text on light colours such as yellow, white on all others. */
    static int inkOn(int colour) {
        double light = 0.299 * (colour >> 16 & 255) + 0.587 * (colour >> 8 & 255) + 0.114 * (colour & 255);
        return light > 170 ? 0xFF1C1C1E : 0xFFFFFFFF;
    }

    static int tint(int tint) {
        return tint(tint, glass, solid);
    }

    /** The colour laid over the glass. Panes that carry a lot of text never become as clear as the Dock. */
    static int tint(int tint, int glass, boolean solid) {
        int a = tint >>> 24, half = GLASS / 2;
        if (solid) a = 255;
        else if (glass < half) a = Math.round(a * (1 - (a > 0x99 ? 0.12f : 0.3f) * (half - glass)));
        else a += Math.round((255 - a) * 0.38f * (glass - half));
        return tint & 0xFFFFFF | a << 24;
    }
}
