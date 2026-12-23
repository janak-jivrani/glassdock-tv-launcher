package app.glassdock;

import android.content.SharedPreferences;

/** The accent colour of everything that is selected. */
final class Look {
    static final String[] NAMES = {"Blue", "Purple", "Pink", "Red", "Orange", "Yellow", "Green", "Graphite"};
    static final int[] COLOURS = {0xFF0A84FF, 0xFFA550A7, 0xFFF74F9E, 0xFFFF453A, 0xFFF7821B, 0xFFFFC600, 0xFF34A853,
            0xFF7D7D83};
    static int accent = COLOURS[0];
    /** The colour of text on the accent. */
    static int ink = 0xFFFFFFFF;

    /** How app icons look, one of the numbers in IconStyle. */
    static int icons;

    private Look() {
    }

    static void load(SharedPreferences prefs) {
        accent = COLOURS[Logic.clamp(prefs.getInt("accent", 0), 0, COLOURS.length - 1)];
        ink = inkOn(accent);
        icons = Logic.clamp(prefs.getInt("icon_style", 0), 0, IconStyle.NAMES.length - 1);
    }

    /** Dark text on light colours such as yellow, white on all others. */
    static int inkOn(int colour) {
        double light = 0.299 * (colour >> 16 & 255) + 0.587 * (colour >> 8 & 255) + 0.114 * (colour & 255);
        return light > 170 ? 0xFF1C1C1E : 0xFFFFFFFF;
    }
}
