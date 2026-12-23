package app.glassdock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Which tiles Control Center has and how they fill its rows: two side by side, or one over the whole width. */
final class Controls {
    static final List<String> ALL = Arrays.asList("Wi-Fi", "Bluetooth", "Dark", "Night Shift", "Sound", "Focus", "Sleep timer",
            "Screen saver", "Notifications", "Recent apps", "Settings", "Now Playing", "Mission Control", "Finder", "Search",
            "All apps", "Inputs", "Lock Screen", "Sleep", "Next desktop", "Send from phone");
    private static final List<String> WIDE = Arrays.asList("Sound", "Now Playing");
    static final String STANDARD = String.join(",", ALL.subList(0, 12));

    private Controls() {
    }

    static List<String> parse(String saved) {
        return Logic.parse(saved == null ? STANDARD : saved, ALL, ALL.size());
    }

    static List<List<String>> rows(List<String> tiles) {
        List<List<String>> out = new ArrayList<>();
        for (String t : tiles) {
            List<String> last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.size() == 1 && !WIDE.contains(t) && !WIDE.contains(last.get(0))) last.add(t);
            else out.add(new ArrayList<>(Arrays.asList(t)));
        }
        return out;
    }

    /** The tiles that are not shown, in their usual order. */
    static List<String> unused(List<String> tiles) {
        List<String> out = new ArrayList<>(ALL);
        out.removeAll(tiles);
        return out;
    }
}
