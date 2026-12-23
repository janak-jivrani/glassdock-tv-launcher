package app.glassdock;

import java.util.ArrayList;
import java.util.List;

/** Several widgets in one place that take turns, saved as {@code stack:<id>;<id>}. */
final class Stacks {
    static final String PREFIX = "stack:";
    static final int MAX = 6;
    /** Minutes between two widgets of a stack; 0 shows only the first. */
    static final int[] EVERY = {0, 1, 5, 15};
    static final String[] NAMES = {"Never", "Every minute", "Every 5 minutes", "Every 15 minutes"};

    private Stacks() {
    }

    static boolean is(String id) {
        return id.startsWith(PREFIX);
    }

    /** The widgets of a stack; a plain widget is its own only part. */
    static List<String> parts(String id) {
        List<String> out = new ArrayList<>();
        if (!is(id)) out.add(id);
        else for (String s : id.substring(PREFIX.length()).split(";")) {
            if (!s.isEmpty() && !is(s) && !out.contains(s) && out.size() < MAX) out.add(s);
        }
        return out;
    }

    /** One id for these widgets: a stack, the widget itself when it is alone, null for none. */
    static String of(List<String> parts) {
        return parts.isEmpty() ? null : parts.size() == 1 ? parts.get(0) : PREFIX + String.join(";", parts);
    }

    /** The widget to show at a minute counted from any fixed moment. */
    static String shown(String id, long minute, int every) {
        if (!is(id)) return id;
        List<String> parts = parts(id);
        if (parts.isEmpty()) return "";
        return parts.get(every <= 0 ? 0 : (int) Math.floorMod(Math.floorDiv(minute, (long) every), (long) parts.size()));
    }

    /** Every widget on the screen, also those inside stacks. */
    static List<String> flat(List<String> ids) {
        List<String> out = new ArrayList<>();
        for (String id : ids) out.addAll(parts(id));
        return out;
    }

    /** The list without a widget, wherever it is. */
    static List<String> without(List<String> ids, String gone) {
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            List<String> parts = parts(id);
            if (id.equals(gone)) continue;
            parts.remove(gone);
            if (!parts.isEmpty()) out.add(of(parts));
        }
        return out;
    }

    /** Puts what stands at {@code from} on top of what stands at {@code to}; unchanged when it would be too high. */
    static List<String> join(List<String> ids, int to, int from) {
        List<String> parts = parts(ids.get(to)), out = new ArrayList<>(ids);
        for (String s : parts(ids.get(from))) if (!parts.contains(s)) parts.add(s);
        if (to == from || parts.size() > MAX) return out;
        out.set(to, of(parts));
        out.remove(from);
        return out;
    }

    /** Lays the widgets of a stack side by side again; unchanged when the screen has no room for them. */
    static List<String> apart(List<String> ids, int at, int max) {
        List<String> parts = parts(ids.get(at)), out = new ArrayList<>(ids);
        if (ids.size() - 1 + parts.size() > max) return out;
        out.remove(at);
        out.addAll(at, parts);
        return out;
    }
}
