package app.glassdock;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TextTest {
    private static Map<String, String> read(String language) throws IOException {
        Path file = Paths.get("src/main/res/values-" + language + "/phrases.xml");
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = Pattern.compile("<item[^>]*>(.*?)\\|(.*?)</item>").matcher(new String(Files.readAllBytes(file), "UTF-8"));
        while (m.find()) out.put(m.group(1).replace("\\'", "'"), m.group(2).replace("\\'", "'"));
        return out;
    }

    private static int count(String s, String what) {
        return s.split(Pattern.quote(what), -1).length;
    }

    @After public void english() {
        Text.phrases = Collections.emptyMap();
    }

    @Test public void languagesAreCompleteAndKeepTheirPlaceholders() throws IOException {
        Map<String, String> hi = read("hi"), gu = read("gu");
        assertTrue(hi.size() > 200);
        assertEquals(hi.keySet(), gu.keySet());
        for (Map<String, String> map : java.util.Arrays.asList(hi, gu)) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                assertFalse(e.getKey(), e.getValue().trim().isEmpty());
                assertEquals(e.getKey(), count(e.getKey(), "#"), count(e.getValue(), "#"));
                assertEquals(e.getKey(), count(e.getKey(), "%s"), count(e.getValue(), "%s"));
            }
            for (String id : Widgets.all()) if (!id.startsWith("city:")) assertTrue(id, map.containsKey(Widgets.name(id)));
            for (String g : Widgets.GROUPS) assertTrue(g, map.containsKey(g));
            for (String n : Wallpapers.NAMES) assertTrue(n, map.containsKey(n));
        }
    }

    @Test public void numbersAndNamesFindTheirPlace() throws IOException {
        Text.phrases = read("hi");
        assertEquals("\u0938\u094d\u0915\u094d\u0930\u0940\u0928 \u092a\u0930: 3 / 14", Text.t("On screen: 3 of 14"));
        assertEquals("0.6 GB \u0916\u093e\u0932\u0940", Text.t("0.6 GB free"));
        assertEquals("Netflix", Text.t("Netflix"));
        assertEquals("2026", Text.t("2026"));
        String[] t = Widgets.text("christmas", new GregorianCalendar(2026, Calendar.DECEMBER, 23), true);
        assertEquals("2", t[0]);
        assertTrue(t[1], t[1].contains("\u0915\u094d\u0930\u093f\u0938\u092e\u0938"));
    }

    @Test public void searchPutsTheBestNameFirst() {
        assertEquals(0, Logic.rank("Netflix", "net"));
        assertEquals(1, Logic.rank("Prime Video", "vid"));
        assertEquals(1, Logic.rank("MX Player TV", "tv mx"));
        assertEquals(2, Logic.rank("YouTube", "tube"));
        assertEquals(-1, Logic.rank("YouTube", "net"));
    }

    @Test public void searchDoesSums() {
        assertEquals("84", Logic.sum("12*7"));
        assertEquals("3.5", Logic.sum("(3 + 4) / 2"));
        assertEquals("0.3", Logic.sum("0.1+0.2"));
        assertEquals("30", Logic.sum("200 \u00d7 15%"));
        assertEquals("-6", Logic.sum("2*-3"));
        for (String s : new String[]{"5", "12*", "(1+2", "1/0", "1+a", "", "-", "2026-", "1..2+3", "+", "()", "x"}) {
            assertNull(s, Logic.sum(s));
        }
    }
}
