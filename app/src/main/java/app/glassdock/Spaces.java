package app.glassdock;

import java.util.ArrayList;
import java.util.List;

/**
 * Desktops, each with its own widgets and wallpaper; the Dock is the same on all. Saved as {@code id:hexname,...}.
 * The first desktop uses the plain settings, the others settings with their number behind an @.
 */
final class Spaces {
    static final int MAX = 6;

    static final class Space {
        final int id;
        String name;

        Space(int id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private Spaces() {
    }

    /** Never empty: without anything saved there is one desktop without a name. */
    static List<Space> parse(String saved) {
        List<Space> out = new ArrayList<>();
        if (saved != null) for (String part : saved.split(",")) {
            int cut = part.indexOf(':');
            if (cut <= 0 || cut > 2 || !part.substring(0, cut).matches("[1-9][0-9]?") || out.size() >= MAX) continue;
            int id = Integer.parseInt(part.substring(0, cut));
            if (at(out, id) < 0) out.add(new Space(id, Widgets.unhex(part.substring(cut + 1))));
        }
        if (out.isEmpty()) out.add(new Space(1, ""));
        return out;
    }

    static String format(List<Space> list) {
        StringBuilder out = new StringBuilder();
        for (Space s : list) out.append(out.length() > 0 ? "," : "").append(s.id).append(':').append(Widgets.hex(s.name));
        return out.toString();
    }

    /** Where a desktop stands in the list, or -1. */
    static int at(List<Space> list, int id) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).id == id) return i;
        return -1;
    }

    /** The smallest number no desktop has. */
    static int free(List<Space> list) {
        int id = 1;
        while (at(list, id) >= 0) id++;
        return id;
    }

    static String key(String setting, int id) {
        return id <= 1 ? setting : setting + "@" + id;
    }
}
