package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Nothing may be built that the remote cannot reach, and nothing may open that Back cannot close. Read from the sources. */
public class NavigationTest {
    private static final Path DIR = Paths.get("src/main/java/app/glassdock");

    private static String read(String file) throws IOException {
        return new String(Files.readAllBytes(DIR.resolve(file)), "UTF-8");
    }

    /** The text of a method, from its head to the brace that closes it. */
    private static String body(String source, String head) {
        int at = source.indexOf(head);
        assertTrue(head, at >= 0);
        int i = source.indexOf('{', at), deep = 0;
        do {
            if (source.charAt(i) == '{') deep++;
            if (source.charAt(i) == '}') deep--;
            i++;
        } while (deep > 0);
        return source.substring(at, i);
    }

    private static List<String> words(String code) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]*)\"").matcher(code);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    private static List<String> list(String source, String name) {
        int at = source.indexOf(name);
        assertTrue(name, at >= 0);
        return words(source.substring(at, source.indexOf("}", at)));
    }

    @Test public void everyFeatureHasSeveralWaysIn() throws IOException {
        String s = read("DockActivity.java");
        String menus = body(s, "private void openBar()"), search = body(s, "places()\n".trim() + " {"), pages = s.substring(s.indexOf("private void visit("));
        List<String> side = list(s, "String[] SIDE = {"), keys = list(s, "DOES = {");
        for (String feature : new String[]{"Mission Control", "Finder", "Control Center", "Edit controls", "Lock Screen", "Focus", "Wallpaper",
                "Screen saver", "Recent apps", "Widget gallery", "Liquid Glass", "Folder colour", "Reduce motion", "Increase contrast",
                "Reduce transparency", "Text size", "Notification Center widgets", "Folders in the Dock", "Send from phone", "Photos"}) {
            int ways = (menus.contains("add(\"" + feature + "\"") ? 1 : 0) + (side.contains(feature) ? 1 : 0)
                    + (keys.contains(feature) ? 1 : 0) + (Controls.ALL.contains(feature) ? 1 : 0)
                    + (search.contains("\"" + feature + "\"") || side.contains(feature) ? 1 : 0)
                    + (Pattern.compile("\\(p, \"" + feature + "\"|p\\.add\\(\"" + feature + "\"|p\\.grid\\([^,]*, \"" + feature + "\"")
                    .matcher(pages).find() ? 1 : 0);
            assertTrue(feature + " has " + ways, ways >= 2);
        }
    }

    @Test public void everyNameInAMenuLeadsSomewhere() throws IOException {
        String s = read("DockActivity.java"), open = body(s, "void openTile(String name) {\n            if (!loaded"), visit = body(s, "private void visit(String name)");
        for (String page : list(s, "String[] SIDE = {")) assertTrue(page, visit.contains("case \"" + page + "\""));
        for (String key : list(s, "DOES = {")) assertTrue(key, open.contains("case \"" + key + "\""));
        String centre = read("ControlCenter.java"), ok = body(centre, "protected void ok()");
        for (String tile : Controls.ALL) {
            assertTrue(tile, ok.contains("case \"" + tile + "\"") || open.contains("case \"" + tile + "\""));
            assertTrue(tile, Glyphs.has(tile.equals("Dark") ? "Appearance" : tile));
        }
        assertTrue("the clock opens Notification Center", body(s, "private void clickBar()").contains("openTile(\"Notifications\")"));
        // Everything that asks for a window by name asks for one that exists.
        Matcher m = Pattern.compile("openTile\\(\"([^\"]+)\"\\)").matcher(s);
        while (m.find()) assertTrue(m.group(1), open.contains("case \"" + m.group(1) + "\""));
        m = Pattern.compile("\\bto\\((?:\"([^\"]+)\"|section), \"([^\"]+)\"\\)").matcher(s);
        while (m.find()) assertTrue(m.group(2), Pattern.compile("(p\\.add|\\(p,)\\(?\\s*\"" + Pattern.quote(m.group(2)) + "\"").matcher(s).find());
    }

    @Test public void backAlwaysLeadsOut() throws IOException {
        List<Path> files;
        try (java.util.stream.Stream<Path> all = Files.list(DIR)) {
            files = all.collect(Collectors.toList());
        }
        int windows = 0;
        for (Path file : files) {
            String s = read(file.getFileName().toString());
            if (!s.contains("extends Sheet") && !s.contains("extends Dialog")) continue;
            windows++;
            assertFalse(file + " may not refuse Back", s.contains("setCancelable(false)"));
            if (s.contains("void onBackPressed()")) assertTrue(file + "", body(s, "void onBackPressed()").contains("super.onBackPressed()"));
        }
        assertTrue(windows > 10);
        // A panel of Settings without a way back closes; a menu entry never has an empty action by mistake.
        assertTrue(read("DockActivity.java").contains("else if (popup != null) dismiss();"));
    }

    @Test public void theControlsSurviveEditingAndJunk() {
        assertEquals(10, Controls.parse(null).size());
        assertEquals(Collections.emptyList(), Controls.parse(""));
        assertEquals(Arrays.asList("Sound", "Focus"), Controls.parse("Sound,nonsense,Focus,Sound"));
        for (String tile : Controls.ALL) {
            List<String> without = new ArrayList<>(Controls.parse(null));
            without.remove(tile);
            assertTrue(Controls.unused(without).contains(tile));
        }
        for (List<String> row : Controls.rows(Controls.ALL)) {
            assertTrue(row.size() == 1 || row.size() == 2);
            if (row.contains("Sound") || row.contains("Now Playing")) assertEquals(1, row.size());
        }
        int n = 0;
        for (List<String> row : Controls.rows(Controls.ALL)) n += row.size();
        assertEquals(Controls.ALL.size(), n);
    }

    @Test public void focusModesSurviveSavingAndJunk() {
        for (String junk : new String[]{null, "", "x", "0:41:1:-1:0:0:", "2:41:9:-1:0:0:", "2::1:-1:0:0:", "2:41:1:5:0:0:"}) {
            List<Focus> list = Focus.parse(junk);
            assertEquals(junk, 1, list.size());
            assertEquals("Do Not Disturb", list.get(0).name);
        }
        List<Focus> list = Focus.parse("");
        Focus movie = new Focus(Focus.free(list), "Film: \u0a85, +1", 1);
        movie.look = 2;
        movie.space = 3;
        movie.shift = true;
        movie.apps.add("a.b");
        movie.apps.add("c.d");
        list.add(movie);
        Focus back = Focus.find(Focus.parse(Focus.format(list)), 2);
        assertEquals(movie.name, back.name);
        assertEquals(movie.apps, back.apps);
        assertEquals(2, back.look);
        assertEquals(3, back.space);
        assertTrue(back.shift);
        for (String kind : Focus.KINDS) assertTrue(kind, Glyphs.has(kind));
        assertEquals("focus", Focus.key(1));
        assertNotEquals(Focus.key(1), Focus.key(2));
    }

    @Test public void theGlassGoesFromClearToSolid() {
        for (int tint : new int[]{0x33101218, 0x66101218, 0xA6181A22, 0xC7222430}) {
            assertEquals(tint, Look.tint(tint, Look.GLASS / 2, false));
            assertEquals(255, Look.tint(tint, 0, true) >>> 24);
            for (int i = 1; i <= Look.GLASS; i++) assertTrue(Look.tint(tint, i, false) >>> 24 > Look.tint(tint, i - 1, false) >>> 24);
            assertEquals(tint & 0xFFFFFF, Look.tint(tint, 0, false) & 0xFFFFFF);
        }
    }

    @Test public void theFullDockFitsWithTwoLines() {
        for (int side = 0; side < 3; side++) for (int n = 3; n <= Logic.MAX_DOCK + 11; n++) for (float mag : new float[]{0, 0.72f}) {
            float s = Logic.dockScale(1.2f, n, mag, side, 2);
            assertTrue(s > 0.25f && (n * 108 + 52 + 44 + 92 * mag * 2.32f) * s <= (side == 0 ? 1881 : 991));
        }
    }

    @Test public void sizesAndLengthsAreShort() {
        assertEquals("0 B", Media.size(0));
        assertEquals("1.0 MB", Media.size(999_999));
        assertEquals("12 MB", Media.size(12_300_000));
        assertEquals("2.5 GB", Media.size(2_500_000_000L));
        assertEquals("0:05", Media.length(5));
        assertEquals("1:02:03", Media.length(3723));
    }

    @Test public void aBackupKeepsTheNewSettingsButNeverLocksAnybodyOut() {
        java.util.Map<String, Object> all = new java.util.HashMap<>();
        all.put("glass", 4);
        all.put("controls", "Sound,Focus");
        all.put("focus_modes", "2:41:1:-1:0:0:a.b");
        all.put("focus2_from", 21);
        all.put("lock_pin", 1);
        all.put("focus_on", 2);
        java.util.Map<String, Object> back = Backup.read(Backup.write(all));
        assertEquals(4, back.size());
        assertFalse(back.containsKey("lock_pin"));
        assertEquals(21, back.get("focus2_from"));
    }
}
