package app.glassdock;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The look and layout as a readable text. The PIN, the locked apps and Kids mode are left out on purpose: a file must
 * neither give the PIN away nor open what it closes. Reading takes only known settings of the right kind and size, so
 * a damaged file cannot harm the home screen.
 */
final class Backup {
    static final String HEAD = "GlassDock backup 1";
    /** Settings that are a number, with the largest one allowed. */
    private static final Map<String, Integer> NUMBERS = new HashMap<>();
    private static final String TEXTS = "(widgets|wallpaper)(@[1-9][0-9]?)?|dock|folders|language|spaces|shortcuts|weather_city"
            + "|key_(home2|hold|back|play|(red|green|yellow|blue)(_hold)?)|controls|dock_folders|notice_widgets|focus_modes|lock_message";

    static {
        Object[] all = {"appearance", 2, "accent", Look.NAMES.length - 1, "icon_style", IconStyle.NAMES.length - 1, "badges", 1,
                "banners", 1, "dock_hide", 1, "dock_side", 2, "dock_size", 2, "dock_zoom", 2,
                "saver_style", Savers.NAMES.length - 1, "shift_warmth", 2, "slides_every", Photos.EVERY.length - 1,
                "slides_from", 1, "photos_from", 1, "sounds", 1, "widget_place", 8, "widget_size", 2, "stack_every", Stacks.EVERY.length - 1,
                "weather_unit", 1, "screen_time", 1, "space", 99, "focus_daily", 1, "focus_from", 23, "focus_to", 23,
                "shift_daily", 1, "shift_from", 23, "shift_to", 23, "glass", Look.GLASS, "solid", 1, "contrast", 1, "still", 1,
                "text_size", 2, "folder_colour", Look.NAMES.length, "dock_bounce", 1, "dock_dots", 1, "dock_recent", 1,
                "dock_finder", 1, "lock_on", 1, "lock_saver", 1};
        for (int i = 0; i < all.length; i += 2) NUMBERS.put((String) all[i], (Integer) all[i + 1]);
    }

    private Backup() {
    }

    /** The largest number a setting may have, or null when it is no number. Every Focus mode has hours of its own. */
    private static Integer most(String key) {
        return NUMBERS.get(key.replaceFirst("^focus[1-9][0-9]?_(daily|from|to)$", "focus_$1"));
    }

    static boolean covers(String key) {
        return most(key) != null || key.matches(TEXTS);
    }

    static String write(Map<String, ?> settings) {
        StringBuilder out = new StringBuilder(HEAD).append('\n');
        for (Map.Entry<String, ?> e : new TreeMap<String, Object>(settings).entrySet()) {
            boolean number = e.getValue() instanceof Integer;
            if (!covers(e.getKey()) || !number && !(e.getValue() instanceof String)) continue;
            out.append(e.getKey()).append('=').append(e.getValue().toString().replace("\\", "\\\\").replace("\n", "\\n"))
                    .append('\n');
        }
        return out.toString();
    }

    /** The settings of a backup, numbers as Integer and texts as String; null when this is no backup. */
    static Map<String, Object> read(String text) {
        String[] lines = text == null ? new String[0] : text.split("\r?\n");
        if (lines.length == 0 || !lines[0].trim().equals(HEAD)) return null;
        Map<String, Object> out = new TreeMap<>();
        for (String line : lines) {
            int cut = line.indexOf('=');
            if (cut <= 0) continue;
            String key = line.substring(0, cut), value = line.substring(cut + 1);
            Integer most = most(key);
            if (most != null) {
                if (value.matches("[0-9]{1,3}") && Integer.parseInt(value) <= most) out.put(key, Integer.parseInt(value));
            } else if (covers(key)) out.put(key, unescape(value));
        }
        return out;
    }

    private static String unescape(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                c = s.charAt(++i);
                if (c == 'n') c = '\n';
            }
            out.append(c);
        }
        return out.toString();
    }
}
