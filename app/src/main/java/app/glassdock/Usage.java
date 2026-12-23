package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Screen Time: seconds per app and day, counted by the Home helper while the owner has it switched on. It is kept on
 * the TV for two weeks and is not part of a backup.
 */
final class Usage {
    static final int KEEP = 14;

    private Usage() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("usage", Context.MODE_PRIVATE);
    }

    static boolean on(Context c) {
        return c.getSharedPreferences("dock_home", Context.MODE_PRIVATE).getInt("screen_time", 0) == 1;
    }

    /** The day so many days ago as yyyymmdd. */
    static String day(Calendar now, int ago) {
        Calendar c = (Calendar) now.clone();
        c.add(Calendar.DAY_OF_MONTH, -ago);
        return String.valueOf(c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH));
    }

    static Map<String, Integer> parse(String saved) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (saved != null) for (String s : saved.split(",")) {
            int cut = s.indexOf('=');
            if (cut > 0 && s.substring(cut + 1).matches("[0-9]{1,6}")) {
                out.merge(s.substring(0, cut), Integer.parseInt(s.substring(cut + 1)), Integer::sum);
            }
        }
        return out;
    }

    static String format(Map<String, Integer> day) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Integer> e : day.entrySet()) {
            out.append(out.length() > 0 ? "," : "").append(e.getKey()).append('=').append(e.getValue());
        }
        return out.toString();
    }

    static int sum(Map<String, Integer> day) {
        int out = 0;
        for (int s : day.values()) out += s;
        return out;
    }

    static Map<String, Integer> read(Context c, int ago) {
        return parse(prefs(c).getString(day(Calendar.getInstance(), ago), ""));
    }

    static void add(Context c, String pkg, int seconds) {
        Calendar now = Calendar.getInstance();
        SharedPreferences p = prefs(c);
        String today = day(now, 0), oldest = day(now, KEEP);
        Map<String, Integer> day = parse(p.getString(today, ""));
        day.merge(pkg, seconds, Integer::sum);
        SharedPreferences.Editor e = p.edit().putString(today, format(day));
        for (String key : p.getAll().keySet()) if (key.compareTo(oldest) <= 0) e.remove(key);
        e.apply();
    }

    /** "1 h 25 min", "25 min" or "Less than 1 min". */
    static String length(int seconds) {
        int min = seconds / 60;
        return min == 0 ? seconds == 0 ? "0 min" : "Less than 1 min" : min < 60 ? min + " min"
                : min % 60 == 0 ? min / 60 + " h" : min / 60 + " h " + min % 60 + " min";
    }
}
