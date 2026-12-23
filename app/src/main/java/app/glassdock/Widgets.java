package app.glassdock;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * The widget gallery. All of it works offline. Most widgets are one big line and one small line, made here from the
 * date alone; the ones that need a drawing or the TV's state are handled in DockActivity.
 *
 * A widget the owner made carries its content in its id: {@code note:<hex text>}, {@code count:<yyyymmdd>:<hex name>}
 * and {@code city:<time zone>}. Hex keeps commas and colons out of the saved list.
 */
final class Widgets {
    static final String[] GROUPS = {"Time", "Calendar", "Progress", "Countdowns", "TV and network", "Fun",
            "World clocks", "Weather", "Media"};
    /** Id to shown name, in gallery order. */
    private static final Map<String, String> NAMES = new LinkedHashMap<>();
    private static final Map<String, Integer> GROUP = new LinkedHashMap<>();

    private static void add(int group, String... idsAndNames) {
        for (int i = 0; i < idsAndNames.length; i += 2) {
            NAMES.put(idsAndNames[i], idsAndNames[i + 1]);
            GROUP.put(idsAndNames[i], group);
        }
    }

    static {
        add(0, "clock", "Analog clock", "time", "Digital clock", "world", "Four world clocks", "words", "Time in words",
                "utc", "UTC time", "binary", "Binary clock", "greeting", "Greeting");
        add(1, "calendar", "Calendar", "date", "Date", "weekday", "Weekday", "month", "Month", "week", "Week number",
                "dayofyear", "Day of the year", "quarter", "Quarter", "season", "Season", "moon", "Moon phase",
                "isodate", "ISO date", "leap", "Next leap year", "roman", "Year in Roman numerals");
        add(2, "day", "Day progress", "weekring", "Week progress", "monthring", "Month progress",
                "year", "Year progress", "decade", "Decade progress");
        add(3, "weekend", "Weekend", "monthend", "End of the month", "newyear", "New Year", "christmas", "Christmas",
                "valentine", "Valentine's Day", "halloween", "Halloween", "fullmoon", "Full moon",
                "newmoon", "New moon", "midnight", "Midnight");
        add(4, "system", "Memory and storage", "memory", "Memory", "storage", "Storage", "network", "Network",
                "uptime", "Time since restart", "apps", "Installed apps", "android", "Android version",
                "model", "TV model", "screen", "Screen", "cores", "Processor cores");
        add(5, "thought", "Thought of the day", "word", "Word of the day", "tip", "Remote tip", "dice", "Daily dice",
                "coin", "Daily coin flip", "lucky", "Lucky number", "animal", "Zodiac year", "zodiac", "Star sign");
        add(7, "weather", "Weather now", "forecast", "Five days");
        add(8, "photos", "Photos", "playing", "Now Playing");
        for (String zone : new String[]{"Asia/Kolkata", "Europe/London", "Europe/Paris", "Europe/Berlin",
                "Europe/Madrid", "Europe/Rome", "Europe/Istanbul", "Europe/Moscow", "Africa/Cairo", "Africa/Lagos",
                "Africa/Nairobi", "Africa/Johannesburg", "Asia/Dubai", "Asia/Karachi", "Asia/Dhaka", "Asia/Bangkok",
                "Asia/Singapore", "Asia/Hong_Kong", "Asia/Shanghai", "Asia/Seoul", "Asia/Tokyo", "Australia/Sydney",
                "Pacific/Auckland", "America/New_York", "America/Chicago", "America/Los_Angeles", "America/Toronto",
                "America/Mexico_City", "America/Sao_Paulo"}) add(6, "city:" + zone, city(zone));
    }

    private Widgets() {
    }

    static List<String> all() {
        return new ArrayList<>(NAMES.keySet());
    }

    /** The name of the group a widget belongs to, whose icon it shows in lists. */
    static String group(String id) {
        Integer group = GROUP.get(id);
        return Stacks.is(id) ? "Widget stack" : group != null ? GROUPS[group] : id.startsWith("note:") ? "Note" : id.startsWith("count:") ? "Countdown"
                : "World clocks";
    }

    static List<String> inGroup(int group) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : GROUP.entrySet()) if (e.getValue() == group) out.add(e.getKey());
        return out;
    }

    /** 0 analog, 1 digital, 2 both, -1 neither. */
    static int clockStyle(List<String> ids) {
        List<String> all = Stacks.flat(ids);
        boolean analog = all.contains("clock"), digital = all.contains("time");
        return analog && digital ? 2 : digital ? 1 : analog ? 0 : -1;
    }

    /** The same widgets with the clock changed where it stands, or put first if there was none. */
    static List<String> withClock(List<String> ids, int style) {
        List<String> out = new ArrayList<>(ids);
        for (String s : new String[]{"clock", "time"}) if (!ids.contains(s)) out = Stacks.without(out, s);   // out of a stack
        int a = out.indexOf("clock"), d = out.indexOf("time");
        int at = a < 0 ? Math.max(d, 0) : d < 0 ? a : Math.min(a, d);
        out.remove("clock");
        out.remove("time");
        if (style != 0) out.add(at, "time");
        if (style != 1) out.add(at, "clock");
        return out;
    }

    /** Every zone of the form Area/City, for a clock of any place. */
    static List<String> zones(String area) {
        List<String> out = new ArrayList<>();
        for (String z : TimeZone.getAvailableIDs()) if (z.startsWith(area + "/")) out.add(z);
        Collections.sort(out);
        return out;
    }

    static String city(String zone) {
        return zone.substring(zone.lastIndexOf('/') + 1).replace('_', ' ');
    }

    /** The saved widgets, without blanks, repeats or ids this version cannot draw. */
    static List<String> parse(String saved) {
        List<String> out = new ArrayList<>();
        if (saved == null) return out;
        for (String s : saved.split(",")) {
            String id = s.trim();
            if (valid(id) && !out.contains(id) && out.size() < Logic.MAX_WIDGETS) out.add(id);
        }
        return out;
    }

    static boolean valid(String id) {
        if (NAMES.containsKey(id)) return true;
        if (Stacks.is(id)) {
            List<String> parts = Stacks.parts(id);
            for (String s : parts) if (!valid(s)) return false;
            return parts.size() > 1 && Stacks.of(parts).equals(id);
        }
        if (id.startsWith("city:")) return Arrays.asList(TimeZone.getAvailableIDs()).contains(id.substring(5));
        if (id.startsWith("note:")) return !unhex(id.substring(5)).isEmpty();
        return id.startsWith("count:") && id.length() > 15 && id.charAt(14) == ':' && day(id.substring(6, 14)) != null
                && !unhex(id.substring(15)).isEmpty();
    }

    static String name(String id) {
        String known = NAMES.get(id);
        if (known != null) return known;
        if (Stacks.is(id)) return "Stack of " + Stacks.parts(id).size() + " widgets";
        if (id.startsWith("city:")) return city(id.substring(5));
        if (id.startsWith("note:")) return Text.f("Note: %s", unhex(id.substring(5)));
        if (id.startsWith("count:")) return Text.f("Countdown: %s", unhex(id.substring(15)));
        return id;
    }

    static boolean custom(String id) {
        return id.startsWith("note:") || id.startsWith("count:");
    }

    /** A note widget, or null when there is nothing to show. */
    static String note(String text) {
        String t = shorten(text, 90);
        return t.isEmpty() ? null : "note:" + hex(t);
    }

    /** A countdown to a day written as yyyy-mm-dd, or null when the name is empty or the day does not exist. */
    static String countdown(String name, String date) {
        String t = shorten(name, 40), digits = date.replaceAll("[^0-9]", "");
        return t.isEmpty() || digits.length() != 8 || day(digits) == null ? null : "count:" + digits + ":" + hex(t);
    }

    private static String shorten(String s, int max) {
        String t = s.trim().replaceAll("\\s+", " ");
        if (t.length() <= max) return t;
        // Never cut an emoji in half.
        return t.substring(0, Character.isHighSurrogate(t.charAt(max - 1)) ? max - 1 : max);
    }

    static String hex(String s) {
        StringBuilder out = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    static String unhex(String s) {
        if (s.length() % 2 != 0 || !s.matches("[0-9a-f]*")) return "";
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return new String(b, StandardCharsets.UTF_8);
    }

    static Calendar day(String yyyymmdd) {
        if (!yyyymmdd.matches("[0-9]{8}")) return null;
        int y = Integer.parseInt(yyyymmdd.substring(0, 4)), m = Integer.parseInt(yyyymmdd.substring(4, 6)),
                d = Integer.parseInt(yyyymmdd.substring(6));
        if (y < 1900 || m < 1 || m > 12 || d < 1) return null;
        Calendar c = new GregorianCalendar(y, m - 1, 1);
        if (d > c.getActualMaximum(Calendar.DAY_OF_MONTH)) return null;
        c.set(Calendar.DAY_OF_MONTH, d);
        return c;
    }

    /** Whole days between two dates, whatever the clocks did in between. */
    static int daysBetween(Calendar from, Calendar to) {
        return (int) (number(to) - number(from));
    }

    private static long number(Calendar c) {
        Calendar u = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        u.clear();
        u.set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        return Math.floorDiv(u.getTimeInMillis(), 86400000L);
    }

    private static String[] until(Calendar now, int month, int date, String name) {
        Calendar next = new GregorianCalendar(now.get(Calendar.YEAR), month, date);
        if (daysBetween(now, next) < 0) next = new GregorianCalendar(now.get(Calendar.YEAR) + 1, month, date);
        return days(daysBetween(now, next), name);
    }

    private static String[] days(int n, String name) {
        if (n == 0) return new String[]{"Today", name};
        String pattern = (Math.abs(n) == 1 ? "day" : "days") + (n > 0 ? " to %s" : " since %s");
        return new String[]{String.valueOf(Math.abs(n)), Text.f(pattern, Text.t(name))};
    }

    /** How full a ring widget is, from 0 to 1, or -1 when the id is not a ring made from the date. */
    static float ring(String id, Calendar now) {
        float day = (now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)) / 1440f;
        switch (id) {
            case "day": return day;
            case "weekring":
                return ((now.get(Calendar.DAY_OF_WEEK) - now.getFirstDayOfWeek() + 7) % 7 + day) / 7;
            case "monthring":
                return (now.get(Calendar.DAY_OF_MONTH) - 1 + day) / now.getActualMaximum(Calendar.DAY_OF_MONTH);
            case "year":
                return (now.get(Calendar.DAY_OF_YEAR) - 1 + day) / now.getActualMaximum(Calendar.DAY_OF_YEAR);
            case "decade":
                return (now.get(Calendar.YEAR) % 10 + ring("year", now)) / 10;
            default: return -1;
        }
    }

    /** The big and the small line of a text widget, or null when the id is drawn some other way. */
    static String[] text(String id, Calendar now, boolean h24) {
        int hour = now.get(Calendar.HOUR_OF_DAY), minute = now.get(Calendar.MINUTE);
        int year = now.get(Calendar.YEAR), month = now.get(Calendar.MONTH), date = now.get(Calendar.DAY_OF_MONTH);
        int today = (int) number(now);
        String clock = h24 ? "H:mm" : "h:mm";
        if (id.startsWith("city:")) {
            TimeZone zone = TimeZone.getTimeZone(id.substring(5));
            int minutes = (zone.getOffset(now.getTimeInMillis())
                    - now.getTimeZone().getOffset(now.getTimeInMillis())) / 60000;
            String gap = minutes == 0 ? "" : String.format(Locale.ROOT, minutes % 60 == 0 ? "  %+dh" : "  %+d:%02d",
                    minutes / 60, Math.abs(minutes % 60));
            if (minutes < 0 && minutes > -60) gap = "  -0:" + -minutes;
            return new String[]{format(now, clock, zone), city(id.substring(5)) + gap};
        }
        if (id.startsWith("note:")) return new String[]{unhex(id.substring(5)), ""};
        if (id.startsWith("count:")) {
            return days(daysBetween(now, day(id.substring(6, 14))), unhex(id.substring(15)));
        }
        switch (id) {
            case "time": return new String[]{format(now, clock, now.getTimeZone()), format(now, "EEEE", now.getTimeZone())};
            case "words": return new String[]{words(hour, minute), ""};
            case "utc": return new String[]{format(now, "HH:mm", TimeZone.getTimeZone("UTC")), "UTC"};
            case "greeting":
                return new String[]{hour < 5 ? "Good night" : hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon"
                        : hour < 22 ? "Good evening" : "Good night", format(now, "EEEE", now.getTimeZone())};
            case "weekday": return new String[]{format(now, "EEE", now.getTimeZone()), format(now, "d MMMM", now.getTimeZone())};
            case "month": return new String[]{format(now, "MMM", now.getTimeZone()), String.valueOf(year)};
            case "week": return new String[]{String.valueOf(now.get(Calendar.WEEK_OF_YEAR)), "Week of the year"};
            case "dayofyear": return new String[]{String.valueOf(now.get(Calendar.DAY_OF_YEAR)), "Day of the year"};
            case "quarter": return new String[]{"Q" + (month / 3 + 1), String.valueOf(year)};
            case "season":
                return new String[]{new String[]{"Winter", "Spring", "Summer", "Autumn"}[(month + 1) % 12 / 3],
                        "North of the equator"};
            case "isodate": return new String[]{String.format(Locale.ROOT, "%d-%02d-%02d", year, month + 1, date), "ISO 8601"};
            case "leap": {
                int y = year;
                while (!new GregorianCalendar().isLeapYear(y)) y++;
                return new String[]{String.valueOf(y), y == year ? "Leap year now" : "Next leap year"};
            }
            case "roman": return new String[]{roman(year), String.valueOf(year)};
            case "weekend": {
                int left = (Calendar.SATURDAY - now.get(Calendar.DAY_OF_WEEK) + 7) % 7;
                return left == 0 || left == 6 ? new String[]{"Now", "Enjoy the weekend"} : days(left, "the weekend");
            }
            case "monthend": return days(now.getActualMaximum(Calendar.DAY_OF_MONTH) - date, "month's end");
            case "newyear": return until(now, Calendar.JANUARY, 1, "New Year");
            case "christmas": return until(now, Calendar.DECEMBER, 25, "Christmas");
            case "valentine": return until(now, Calendar.FEBRUARY, 14, "Valentine's Day");
            case "halloween": return until(now, Calendar.OCTOBER, 31, "Halloween");
            case "fullmoon": return days(toMoon(now, 29.530588853 / 2), "full moon");
            case "newmoon": return days(toMoon(now, 29.530588853), "new moon");
            case "midnight": {
                int left = 1440 - hour * 60 - minute;
                return new String[]{left / 60 + "h " + left % 60 + "m", "to midnight"};
            }
            case "thought": return new String[]{THOUGHTS[Math.floorMod(today, THOUGHTS.length)], ""};
            case "word": return WORDS[Math.floorMod(today, WORDS.length)].split("\\|");
            case "tip": return new String[]{TIPS[Math.floorMod(today, TIPS.length)], ""};
            case "dice": return new String[]{String.valueOf(luck(today, 6) + 1), "Today's dice"};
            case "coin": return new String[]{luck(today + 7777, 2) == 0 ? "Heads" : "Tails", "Today's coin"};
            case "lucky": return new String[]{String.valueOf(luck(today + 999, 99) + 1), "Lucky number"};
            case "animal": {
                // Chinese New Year moves; before the end of January the year has certainly not turned.
                String[] a = {"Rat", "Ox", "Tiger", "Rabbit", "Dragon", "Snake", "Horse", "Goat", "Monkey", "Rooster",
                        "Dog", "Pig"};
                return new String[]{a[Math.floorMod(year - 4, 12)], "Chinese zodiac " + year};
            }
            case "zodiac": return new String[]{sign(month, date), "Star sign today"};
            default: return null;
        }
    }

    private static String format(Calendar now, String pattern, TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.getDefault());
        f.setTimeZone(zone);
        return f.format(now.getTime());
    }

    private static int toMoon(Calendar now, double at) {
        double left = at - Logic.moonAge(now.getTimeInMillis());
        return (int) Math.floor(left < 0 ? left + 29.530588853 : left);
    }

    /** The same number all day, a different one tomorrow. */
    private static int luck(int day, int sides) {
        return new java.util.Random(day * 7919L).nextInt(sides);
    }

    static String words(int hour, int minute) {
        String[] n = {"twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven"};
        String[] m = {"", "five", "ten", "quarter", "twenty", "twenty-five", "half"};
        int five = (minute + 2) / 5;   // to the nearest five minutes
        int h = (hour + (five > 6 ? 1 : 0)) % 12;
        String out = five == 0 ? n[h] + " o'clock" : five == 12 ? n[h] + " o'clock"
                : five <= 6 ? m[five] + " past " + n[h] : m[12 - five] + " to " + n[h];
        return Character.toUpperCase(out.charAt(0)) + out.substring(1);
    }

    static String roman(int n) {
        int[] v = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] s = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < v.length; i++) for (; n >= v[i]; n -= v[i]) out.append(s[i]);
        return out.toString();
    }

    static String sign(int month, int date) {
        String[] s = {"Capricorn", "Aquarius", "Pisces", "Aries", "Taurus", "Gemini", "Cancer", "Leo", "Virgo", "Libra",
                "Scorpio", "Sagittarius", "Capricorn"};
        int[] lastDay = {19, 18, 20, 19, 20, 20, 22, 22, 22, 22, 21, 21};
        return s[date <= lastDay[month] ? month : month + 1];
    }

    private static final String[] THOUGHTS = {"Small steps still move you.", "Rest is part of the work.",
            "Start before you feel ready.", "Kind is never wasted.", "Do one thing well today.",
            "Curiosity beats certainty.", "Finish something small.", "Slow is smooth.", "Ask the simple question.",
            "Good days are built.", "Call someone you miss.", "Less noise, more signal.", "Try it, then judge it.",
            "Leave it better than you found it."};
    private static final String[] WORDS = {"Serene|calm and peaceful", "Zest|great energy", "Lucid|clear and easy to follow",
            "Nimble|quick and light", "Candid|open and honest", "Vivid|bright and strong", "Mellow|soft and relaxed",
            "Tenacious|not giving up", "Placid|not easily upset", "Astute|quick to understand", "Ample|more than enough",
            "Brisk|quick and active", "Novel|new and unusual", "Hearty|warm and friendly"};
    private static final String[] TIPS = {"Hold OK on an app to edit the Dock.", "Press Up to see all apps.",
            "Settings has light and dark looks.", "Home always brings you back here.", "Back closes any panel.",
            "Make your own widget in Settings.", "Inputs are next to Settings."};
}
