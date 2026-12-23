package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;

/**
 * Only chosen apps, for a limited time a day, until somebody enters the PIN. The TV's own settings stay reachable with
 * the button on the remote, so that a forgotten PIN never locks the owner out of the TV.
 */
final class Kids {
    /** Minutes a day; 0 is without limit. */
    static final int[] LIMITS = {0, 30, 60, 90, 120, 180};
    static final String[] NAMES = {"No limit", "30 minutes", "1 hour", "90 minutes", "2 hours", "3 hours"};

    private Kids() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
    }

    static boolean on(SharedPreferences p) {
        return p.getInt("kids", 0) == 1 && Lock.hasPin(p);
    }

    static Set<String> apps(SharedPreferences p) {
        return new HashSet<>(p.getStringSet("kids_apps", new HashSet<>()));
    }

    static boolean allowed(SharedPreferences p, String pkg) {
        return p.getStringSet("kids_apps", new HashSet<>()).contains(pkg);
    }

    /** Seconds left of a day's limit; {@code extra} was given on top. Without limit the largest number there is. */
    static int left(int limitMinutes, int used, int extra) {
        return limitMinutes == 0 ? Integer.MAX_VALUE : Math.max(0, limitMinutes * 60 + extra - used);
    }

    private static boolean today(SharedPreferences p) {
        return p.getString("kids_day", "").equals(Usage.day(Calendar.getInstance(), 0));
    }

    static int left(SharedPreferences p) {
        boolean today = today(p);
        return left(LIMITS[Logic.clamp(p.getInt("kids_limit", 0), 0, LIMITS.length - 1)], today ? p.getInt("kids_used", 0) : 0,
                today ? p.getInt("kids_extra", 0) : 0);
    }

    private static void change(SharedPreferences p, int used, int extra) {
        boolean today = today(p);
        p.edit().putString("kids_day", Usage.day(Calendar.getInstance(), 0))
                .putInt("kids_used", (today ? p.getInt("kids_used", 0) : 0) + used)
                .putInt("kids_extra", (today ? p.getInt("kids_extra", 0) : 0) + extra).apply();
    }

    static void use(SharedPreferences p, int seconds) {
        change(p, seconds, 0);
    }

    /** More time today, counted from now even when the limit was passed long ago. */
    static void more(SharedPreferences p, int minutes) {
        int limit = LIMITS[Logic.clamp(p.getInt("kids_limit", 0), 0, LIMITS.length - 1)] * 60;
        int over = today(p) ? Math.max(0, p.getInt("kids_used", 0) - limit - p.getInt("kids_extra", 0)) : 0;
        change(p, 0, minutes * 60 + over);
    }
}
