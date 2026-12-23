package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class GlyphsTest {
    @Test public void everyShapeCanBeRead() {
        for (Map.Entry<String, String[]> e : Glyphs.SHAPES.entrySet()) {
            assertFalse(e.getKey(), (e.getValue()[0] + e.getValue()[1]).isEmpty());
            for (String text : e.getValue()) {
                String[] t = text.isEmpty() ? new String[0] : text.split(" ");
                for (int i = 0; i < t.length; ) {
                    int n = Glyphs.count(t[i++]);
                    assertTrue(e.getKey() + ": " + text, n >= 0 && i + n <= t.length);
                    for (int k = 0; k < n; k++) Float.parseFloat(t[i++]);
                }
            }
        }
    }

    @Test public void everyMenuEntryHasAnIcon() throws IOException {
        List<String> without = Arrays.asList("No inputs found", "On screen: ");
        String code = new String(Files.readAllBytes(Paths.get("src/main/java/app/glassdock/DockActivity.java")), "UTF-8");
        Matcher m = Pattern.compile("p\\.add\\(\"([^\"]+)\"|\\{\"([^\"]+)\", (?:Settings\\.|\"android)").matcher(code);
        int seen = 0;
        while (m.find()) {
            String name = m.group(1) != null ? m.group(1) : m.group(2);
            seen++;
            assertTrue(name, Glyphs.has(name) || without.contains(name));
        }
        assertTrue("entries: " + seen, seen > 35);
        for (String name : new String[]{"Off", "On", "Small", "Medium", "Large", "Bottom", "Left", "Right", "Top", "Centre",
                "Top left", "Top right", "Bottom left", "Bottom right", "Move up",
                "Move down", "Pause", "Previous", "Next track", "Now Playing", "Dark", "GlassDock",
                "Search", "Inputs", "All apps"}) assertTrue(name, Glyphs.has(name));
        for (String name : Savers.NAMES) assertTrue(name, Glyphs.has(name));
        for (String id : Widgets.all()) assertTrue(id, Glyphs.has(Widgets.group(id)));
    }
}
