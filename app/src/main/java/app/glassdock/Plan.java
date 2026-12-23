package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.format.DateFormat;

import java.util.Calendar;

/** Something that is on for a while, by hand or every day between two hours: the Focus modes and Night Shift. */
final class Plan {
    static final Plan SHIFT = new Plan("shift", 20, 7);
    static final long ALWAYS = Long.MAX_VALUE;

    private final String key;
    private final int from, to;

    private Plan(String key, int from, int to) {
        this.key = key;
        this.from = from;
        this.to = to;
    }

    static Plan focus(int id) {
        return new Plan(Focus.key(id), 22, 7);
    }

    /** Forgets everything about a Focus mode that is removed. */
    void clear(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String part : new String[]{"_until", "_skip", "_pick", "_daily", "_from", "_to"}) e.remove(key + part);
        e.apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
    }

    /** {@code until}: on by hand up to then. {@code skip}: switched off by hand, so the timetable waits until then. */
    static boolean on(long now, int hour, long until, long skip, boolean daily, int from, int to) {
        return now < until || daily && now >= skip && inside(hour, from, to);
    }

    /** Whether an hour lies between two others, also across midnight. The same hour twice means all day. */
    static boolean inside(int hour, int from, int to) {
        return from == to || (from < to ? hour >= from && hour < to : hour >= from || hour < to);
    }

    /** The next moment at which the clock shows this full hour. */
    static long next(long now, int hour) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= now) c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }

    boolean on(Context c) {
        SharedPreferences p = prefs(c);
        return on(System.currentTimeMillis(), Calendar.getInstance().get(Calendar.HOUR_OF_DAY), p.getLong(key + "_until", 0),
                p.getLong(key + "_skip", 0), daily(c), hour(c, true), hour(c, false));
    }

    boolean daily(Context c) {
        return prefs(c).getInt(key + "_daily", 0) == 1;
    }

    int hour(Context c, boolean start) {
        return Logic.clamp(prefs(c).getInt(key + (start ? "_from" : "_to"), start ? from : to), 0, 23);
    }

    /** Which entry of the list switched it on: 1 without end, 2 for an hour, 3 until tomorrow; 0 when none did. */
    int picked(Context c) {
        return System.currentTimeMillis() < prefs(c).getLong(key + "_until", 0) ? prefs(c).getInt(key + "_pick", 1) : 0;
    }

    void start(Context c, int pick) {
        long now = System.currentTimeMillis();
        prefs(c).edit().putInt(key + "_pick", pick).putLong(key + "_skip", 0)
                .putLong(key + "_until", pick == 2 ? now + 3_600_000 : pick == 3 ? next(now, 7) : ALWAYS).apply();
    }

    /** Off now; a timetable in the middle of its hours starts again the next day. */
    void stop(Context c) {
        prefs(c).edit().putLong(key + "_until", 0).putLong(key + "_skip", next(System.currentTimeMillis(), hour(c, false)))
                .apply();
    }

    void daily(Context c, boolean on) {
        prefs(c).edit().putInt(key + "_daily", on ? 1 : 0).putLong(key + "_skip", 0).apply();
    }

    void hour(Context c, boolean start, int hour) {
        prefs(c).edit().putInt(key + (start ? "_from" : "_to"), hour).putLong(key + "_skip", 0).apply();
    }

    static String clock(Context c, int hour) {
        Calendar at = Calendar.getInstance();
        at.set(Calendar.HOUR_OF_DAY, hour);
        at.set(Calendar.MINUTE, 0);
        return DateFormat.getTimeFormat(c).format(at.getTime());
    }

    /** "20:00 - 07:00", or nothing without a timetable. */
    String times(Context c) {
        return daily(c) ? clock(c, hour(c, true)) + " \u2013 " + clock(c, hour(c, false)) : "";
    }
}
