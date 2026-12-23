package app.glassdock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Several actions behind one name, saved as {@code id:hexname:step+step,...}. */
final class Shortcut {
    static final int MAX = 20, STEPS = 8;
    /** Steps without a value of their own, and how they are shown. */
    static final String[] PLAIN = {"focus1", "focus0", "shift1", "shift0", "light", "dark", "auto", "saver", "off"};
    static final String[] NAMES = {"Turn on Focus", "Turn off Focus", "Turn on Night Shift", "Turn off Night Shift",
            "Light", "Dark", "Auto", "Screen saver", "Sleep"};

    final int id;
    String name;
    final List<String> steps = new ArrayList<>();

    Shortcut(int id, String name, String... steps) {
        this.id = id;
        this.name = name;
        this.steps.addAll(Arrays.asList(steps));
    }

    static boolean valid(String step) {
        return Arrays.asList(PLAIN).contains(step) || step.matches("volume=([0-9]|[1-9][0-9]|100)")
                || step.matches("sleep=[1-9][0-9]{0,2}") || step.matches("space=[1-9][0-9]?")
                || step.matches("app=[A-Za-z0-9_.]+") || step.matches("focus=[1-9][0-9]?");
    }

    /** The part of a step behind the equals sign. */
    static String value(String step) {
        return step.substring(step.indexOf('=') + 1);
    }

    static List<Shortcut> parse(String saved) {
        List<Shortcut> out = new ArrayList<>();
        if (saved == null) return out;
        for (String part : saved.split(",")) {
            String[] p = part.split(":", -1);
            if (p.length != 3 || !p[0].matches("[1-9][0-9]{0,2}") || out.size() >= MAX) continue;
            Shortcut s = new Shortcut(Integer.parseInt(p[0]), Widgets.unhex(p[1]));
            if (s.name.isEmpty() || find(out, s.id) != null) continue;
            for (String step : p[2].split("\\+")) if (valid(step) && s.steps.size() < STEPS) s.steps.add(step);
            out.add(s);
        }
        return out;
    }

    static String format(List<Shortcut> list) {
        StringBuilder out = new StringBuilder();
        for (Shortcut s : list) {
            out.append(out.length() > 0 ? "," : "").append(s.id).append(':').append(Widgets.hex(s.name)).append(':')
                    .append(String.join("+", s.steps));
        }
        return out.toString();
    }

    static Shortcut find(List<Shortcut> list, int id) {
        for (Shortcut s : list) if (s.id == id) return s;
        return null;
    }

    static int free(List<Shortcut> list) {
        int id = 1;
        while (find(list, id) != null) id++;
        return id;
    }
}
