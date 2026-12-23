package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class LogicTest {
    private static final List<String> KNOWN = Arrays.asList("a", "b", "c", "d");

    @Test public void parseDropsJunkRepeatsAndUninstalledApps() {
        assertEquals(Arrays.asList("b", "a"), Logic.parse("b,,x, a ,b", KNOWN, 9));
        assertEquals(Arrays.asList("a", "b"), Logic.parse("a,b,c", KNOWN, 2));
        assertTrue(Logic.parse(null, KNOWN, 9).isEmpty());
        assertTrue(Logic.parse("", KNOWN, 9).isEmpty());
    }

    @Test public void toggleAddsRemovesAndRespectsTheLimit() {
        assertEquals(Arrays.asList("a", "b"), Logic.toggle(Collections.singletonList("a"), "b", 2));
        assertEquals(Collections.singletonList("b"), Logic.toggle(Arrays.asList("a", "b"), "a", 2));
        assertEquals(Arrays.asList("a", "b"), Logic.toggle(Arrays.asList("a", "b"), "c", 2));
    }

    @Test public void appearanceFollowsTheChoiceThenTheClock() {
        assertTrue(Logic.dark(Logic.DARK, 12));
        assertFalse(Logic.dark(Logic.LIGHT, 23));
        assertFalse(Logic.dark(Logic.AUTO, 7));
        assertFalse(Logic.dark(Logic.AUTO, 17));
        assertTrue(Logic.dark(Logic.AUTO, 18));
        assertTrue(Logic.dark(Logic.AUTO, 6));
    }

    @Test public void gridFocusNeverLeavesTheApps() {
        for (int count = 0; count <= 40; count++) {
            for (int at = 0; at < Math.max(1, count); at++) {
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int next = Logic.grid(at, d[0], d[1], 7, count);
                    assertTrue(next == -1 && d[1] < 0 || next >= 0 && next < Math.max(1, count));
                }
            }
        }
        assertEquals(-1, Logic.grid(3, 0, -1, 7, 20));
        assertEquals(15, Logic.grid(13, 0, 1, 7, 16));   // a short last row takes the last app
        assertEquals(15, Logic.grid(15, 0, 1, 7, 16));
    }

    @Test public void widgetsStayOnScreenAndNeverOverlap() {
        for (int n = 1; n <= Logic.MAX_WIDGETS; n++) {
            List<float[]> boxes = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                float[] b = Logic.widget(i, n);
                assertTrue(n + "/" + i, b[0] >= 40 && b[0] + b[2] <= 1880 && b[1] >= 80 && b[1] + b[2] <= 850);
                for (float[] o : boxes) {
                    assertTrue(n + "/" + i, b[0] >= o[0] + o[2] || o[0] >= b[0] + b[2]
                            || b[1] >= o[1] + o[2] || o[1] >= b[1] + b[2]);
                }
                boxes.add(b);
            }
        }
    }

    @Test public void onlyOtherHomeScreensAreReplaced() {
        List<String> homes = Collections.singletonList("com.stock/com.stock.Home");
        assertTrue(Logic.replaces("com.stock", "com.stock.Home", homes));
        assertFalse(Logic.replaces("com.stock", "com.stock.Search", homes));
        assertFalse(Logic.replaces(null, "x", homes));
        assertTrue(Logic.replaceable("com.google.android.apps.tv.launcherx", "app.glassdock"));
        assertFalse(Logic.replaceable("app.glassdock", "app.glassdock"));
        assertFalse(Logic.replaceable("com.google.android.tungsten.setupwraith", "app.glassdock"));
        assertFalse(Logic.replaceable("com.android.tv.settings", "app.glassdock"));
    }

    @Test public void helperListKeepsOtherServices() {
        assertEquals("me", Logic.enable(null, "me"));
        assertEquals("me", Logic.enable("null", "me"));
        assertEquals("x:y:me", Logic.enable("x:me:y", "me"));
        assertEquals("x:y", Logic.disable("x:me:y", "me"));
    }

    @Test public void brakeStopsALoopAndRecovers() {
        Logic.Brake b = new Logic.Brake();
        long t = 100_000;
        for (int i = 0; i < 5; i++) assertTrue(b.allow(t + i * 100));
        assertFalse(b.allow(t + 500));
        assertFalse(b.allow(t + 9_000));
        assertTrue(b.allow(t + 10_600));
        Logic.Brake calm = new Logic.Brake();
        for (int i = 0; i < 50; i++) assertTrue(calm.allow(t + i * 1000L));
    }

    @Test public void moonMatchesKnownDates() {
        assertEquals("New moon", Logic.moonName(Logic.moonAge(1735597620000L)));    // 30 Dec 2024 22:27 UTC
        assertEquals("Full moon", Logic.moonName(Logic.moonAge(1736807220000L)));   // 13 Jan 2025 22:27 UTC
        for (long d = 0; d < 400; d++) assertNotNull(Logic.moonName(Logic.moonAge(d * 86400000L)));
    }

    @Test public void picturesShrinkButStillCoverTheScreen() {
        assertEquals(1, Logic.sample(1920, 1080, 1920, 1080));
        assertEquals(2, Logic.sample(4000, 3000, 1920, 1080));
        assertEquals(1, Logic.sample(300, 200, 1920, 1080));
        assertEquals(1, Logic.sample(0, 0, 1920, 1080));
        int n = Logic.sample(60000, 1000, 1920, 1080);
        assertTrue((60000L / n) * (1000 / n) <= 16_000_000L);
    }

    @Test public void coloursMixAndTicksStayOnTheTile() {
        assertEquals(0xFF102030, Logic.mix(0xFF102030, 0xFFFFFFFF, 0));
        assertEquals(0xFFFFFFFF, Logic.mix(0xFF102030, 0xFFFFFFFF, 1));
        for (int i = 0; i < 60; i++) {
            double a = i / 60.0 * 2 * Math.PI;
            assertTrue(Math.abs(Math.sin(a)) * Logic.tick(a) <= 178.1 && Math.abs(Math.cos(a)) * Logic.tick(a) <= 178.1);
        }
    }
}
