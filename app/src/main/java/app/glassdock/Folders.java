package app.glassdock;

import java.util.ArrayList;
import java.util.List;

/** Folders of the app grid, saved as {@code hexname:pkg+pkg,hexname:pkg}. An app is in one folder at most. */
final class Folders {
    static final class Folder {
        String name;
        final List<String> apps = new ArrayList<>();

        Folder(String name) {
            this.name = name;
        }
    }

    private Folders() {
    }

    static List<Folder> parse(String saved) {
        List<Folder> out = new ArrayList<>();
        if (saved == null) return out;
        List<String> seen = new ArrayList<>();
        for (String part : saved.split(",")) {
            int cut = part.indexOf(':');
            if (cut <= 0) continue;
            Folder f;
            try {
                f = new Folder(Widgets.unhex(part.substring(0, cut)));
            } catch (RuntimeException damaged) {
                continue;
            }
            for (String pkg : part.substring(cut + 1).split("\\+")) {
                if (pkg.isEmpty() || seen.contains(pkg)) continue;
                seen.add(pkg);
                f.apps.add(pkg);
            }
            if (!f.apps.isEmpty()) out.add(f);
        }
        return out;
    }

    static String format(List<Folder> folders) {
        StringBuilder out = new StringBuilder();
        for (Folder f : folders) {
            if (f.apps.isEmpty()) continue;
            if (out.length() > 0) out.append(',');
            out.append(Widgets.hex(f.name)).append(':').append(String.join("+", f.apps));
        }
        return out.toString();
    }

    /** Moves an app into a folder, or out of all of them when {@code to} is null. Empty folders disappear. */
    static void put(List<Folder> folders, String pkg, Folder to) {
        for (Folder f : folders) if (f != to) f.apps.remove(pkg);
        if (to != null) {
            if (!to.apps.contains(pkg)) to.apps.add(pkg);
            if (!folders.contains(to)) folders.add(to);
        }
        folders.removeIf(f -> f.apps.isEmpty());
    }

    static Folder of(List<Folder> folders, String pkg) {
        for (Folder f : folders) if (f.apps.contains(pkg)) return f;
        return null;
    }
}
