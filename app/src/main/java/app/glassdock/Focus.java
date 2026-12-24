package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The Focus modes. Each has its own hours and may bring its own look and desktop; notifications of the
 * chosen apps still show a banner. Saved as {@code id:hexname:kind:look:space:shift:app+app,...}. The first one, Do Not
 * Disturb, is always there.
 */
final class Focus {
    static final int MAX = 10;
    /** Kinds to choose from when adding one; the name is also that of the icon. */
    static final String[] KINDS = {"Do Not Disturb", "Movie", "Sleep", "Personal", "Work", "Gaming", "Reading", "Music", "Custom"};
    static final int SAME = -1;

    final int id;
    String name;
    int kind, look = SAME, space;   // look: as in Logic, or SAME; space: the number of a desktop, or 0
    boolean shift;   // Night Shift of the full version; kept so that its backups can be read and written unchanged
    final Set<String> apps = new TreeSet<>();

    Focus(int id, String name, int kind) {
        this.id = id;
        this.name = name;
        this.kind = kind;
    }

    /** The name of its icon. */
    String icon() {
        return KINDS[kind];
    }

    /** The first one keeps the settings it had when there was only one. */
    static String key(int id) {
        return id == 1 ? "focus" : "focus" + id;
    }

    Plan plan() {
        return Plan.focus(id);
    }

    static List<Focus> parse(String saved) {
        List<Focus> out = new ArrayList<>();
        if (saved != null) for (String part : saved.split(",")) {
            String[] p = part.split(":", -1);
            if (p.length != 7 || !p[0].matches("[1-9][0-9]?") || !p[2].matches("[0-9]") || !p[3].matches("-1|[0-2]")
                    || !p[4].matches("[0-9]{1,2}") || !p[5].matches("[01]") || out.size() >= MAX) continue;
            Focus f = new Focus(Integer.parseInt(p[0]), Widgets.unhex(p[1]), Integer.parseInt(p[2]));
            if (find(out, f.id) != null || f.name.isEmpty() && f.id != 1 || f.kind >= KINDS.length) continue;
            f.look = Integer.parseInt(p[3]);
            f.space = Integer.parseInt(p[4]);
            f.shift = p[5].equals("1");
            for (String app : p[6].split("\\+")) if (app.matches("[A-Za-z0-9_.]+")) f.apps.add(app);
            out.add(f);
        }
        if (find(out, 1) == null) out.add(0, new Focus(1, "", 0));
        find(out, 1).name = KINDS[0];
        return out;
    }

    static String format(List<Focus> list) {
        StringBuilder out = new StringBuilder();
        for (Focus f : list) {
            out.append(out.length() > 0 ? "," : "").append(f.id).append(':').append(Widgets.hex(f.name)).append(':').append(f.kind)
                    .append(':').append(f.look).append(':').append(f.space).append(':').append(f.shift ? 1 : 0).append(':')
                    .append(String.join("+", f.apps));
        }
        return out.toString();
    }

    static Focus find(List<Focus> list, int id) {
        for (Focus f : list) if (f.id == id) return f;
        return null;
    }

    static int free(List<Focus> list) {
        int id = 1;
        while (find(list, id) != null) id++;
        return id;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
    }

    static List<Focus> all(Context c) {
        return parse(prefs(c).getString("focus_modes", ""));
    }

    static void save(Context c, List<Focus> list) {
        prefs(c).edit().putString("focus_modes", format(list)).apply();
    }

    /** The one that is on now, or null. One switched on by hand comes before one that follows its hours. */
    static Focus active(Context c) {
        List<Focus> all = all(c);
        for (Focus f : all) if (f.plan().picked(c) > 0) return f;
        for (Focus f : all) if (f.plan().on(c)) return f;
        return null;
    }

    /** Switches one on, and any other that was switched on by hand off. */
    static void start(Context c, int id, int pick) {
        for (Focus f : all(c)) if (f.id != id && f.plan().picked(c) > 0) f.plan().stop(c);
        Plan.focus(id).start(c, pick);
        prefs(c).edit().putInt("focus_last", id).apply();
    }

    static void stop(Context c) {
        for (Focus f : all(c)) if (f.plan().on(c)) f.plan().stop(c);
    }

    /** On or off, as the tile in Control Center does: the mode used last comes back. */
    static void toggle(Context c) {
        int last = prefs(c).getInt("focus_last", 1);
        if (active(c) != null) stop(c);
        else start(c, find(all(c), last) == null ? 1 : last, 1);
    }
}
