package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;

public class WidgetsTest {
    /** Drawn or measured by DockActivity, so they have no text of their own. */
    private static final List<String> DRAWN = Arrays.asList("weather", "forecast", "clock", "calendar", "date", "world", "moon", "binary",
            "system", "memory", "storage", "network", "uptime", "apps", "android", "model", "screen", "cores", "playing", "photos");

    @Test public void galleryIsLargeAndEveryWidgetShowsSomethingEveryDay() {
        assertTrue("" + Widgets.all().size(), Widgets.all().size() >= 50);
        int grouped = 0;
        for (int g = 0; g < Widgets.GROUPS.length; g++) grouped += Widgets.inGroup(g).size();
        assertEquals(Widgets.all().size(), grouped);
        Calendar now = new GregorianCalendar(2026, 0, 1, 0, 0);
        for (int d = 0; d < 800; d++, now.add(Calendar.MINUTE, 1440 + 7)) {
            for (String id : Widgets.all()) {
                float ring = Widgets.ring(id, now);
                assertTrue(id + ring, ring == -1 || ring >= 0 && ring <= 1);
                String[] t = Widgets.text(id, now, d % 2 == 0);
                if (DRAWN.contains(id) || ring >= 0) continue;
                assertNotNull(id, t);
                assertEquals(id, 2, t.length);
                assertFalse(id, t[0].isEmpty());
            }
        }
    }

    @Test public void clockChangesWhereItStands() {
        List<String> ids = Arrays.asList("calendar", "clock", "system");
        assertEquals(Arrays.asList("calendar", "time", "system"), Widgets.withClock(ids, 1));
        assertEquals(Arrays.asList("calendar", "clock", "time", "system"), Widgets.withClock(ids, 2));
        assertEquals(ids, Widgets.withClock(Widgets.withClock(ids, 2), 0));
        assertEquals(Arrays.asList("time", "system"), Widgets.withClock(Arrays.asList("system"), 1));
        for (int style = 0; style < 3; style++) assertEquals(style, Widgets.clockStyle(Widgets.withClock(ids, style)));
        assertEquals(-1, Widgets.clockStyle(Arrays.asList("system")));
    }

    @Test public void savedListSurvivesJunk() {
        assertEquals(Arrays.asList("clock", "city:Asia/Kolkata"),
                Widgets.parse("clock,,gone,clock, city:Asia/Kolkata,city:Mars/Base,note:zz,note:,count:20260230:41,count:"));
        assertTrue(Widgets.parse(null).isEmpty());
        assertEquals(Logic.MAX_WIDGETS, Widgets.parse(String.join(",", Widgets.all())).size());
    }

    @Test public void ownWidgetsKeepTheirText() {
        String id = Widgets.note("  Buy milk, eggs:  \u0928\u092e\u0938\u094d\u0924\u0947 \ud83c\udf89 ");
        assertEquals(id, Widgets.parse("clock," + id).get(1));
        assertEquals("Buy milk, eggs: \u0928\u092e\u0938\u094d\u0924\u0947 \ud83c\udf89",
                Widgets.text(id, Calendar.getInstance(), true)[0]);
        assertNull(Widgets.note("   "));
        StringBuilder emoji = new StringBuilder("a");
        for (int i = 0; i < 100; i++) emoji.append("\ud83c\udf89");
        assertFalse(Widgets.unhex(Widgets.note(emoji.toString()).substring(5)).contains("?"));
    }

    @Test public void countdownCountsWholeDays() {
        String id = Widgets.countdown("Holiday", "2027-01-02");
        assertArrayEquals(new String[]{"10", "days to Holiday"},
                Widgets.text(id, new GregorianCalendar(2026, 11, 23, 23, 59), true));
        assertArrayEquals(new String[]{"Today", "Holiday"},
                Widgets.text(id, new GregorianCalendar(2027, 0, 2, 0, 0), true));
        assertArrayEquals(new String[]{"1", "day since Holiday"},
                Widgets.text(id, new GregorianCalendar(2027, 0, 3, 5, 0), true));
        assertNull(Widgets.countdown("x", "2027-02-30"));
        assertNull(Widgets.countdown("", "2027-02-20"));
        assertArrayEquals(new String[]{"2", "days to Christmas"},
                Widgets.text("christmas", new GregorianCalendar(2026, 11, 23), true));
        assertArrayEquals(new String[]{"364", "days to Christmas"},
                Widgets.text("christmas", new GregorianCalendar(2026, 11, 26), true));
    }

    @Test public void timeReadsNaturally() {
        assertEquals("Ten o'clock", Widgets.words(10, 2));
        assertEquals("Half past ten", Widgets.words(10, 30));
        assertEquals("Quarter to eleven", Widgets.words(22, 45));
        assertEquals("Twelve o'clock", Widgets.words(23, 58));
        for (int m = 0; m < 1440; m++) assertFalse(Widgets.words(m / 60, m % 60).startsWith(" "));
        Calendar now = new GregorianCalendar(TimeZone.getTimeZone("Asia/Kolkata"));
        now.setTimeInMillis(1766469600000L);   // 23 Dec 2025 06:00 UTC
        assertArrayEquals(new String[]{"6:00", "London  -5:30"}, Widgets.text("city:Europe/London", now, true));
        assertArrayEquals(new String[]{"11:30", "Kolkata"}, Widgets.text("city:Asia/Kolkata", now, true));
        assertArrayEquals(new String[]{"11:45", "Kathmandu  +0:15"}, Widgets.text("city:Asia/Kathmandu", now, true));
    }

    @Test public void datesAndNames() {
        assertEquals("MMXXVI", Widgets.roman(2026));
        assertEquals("Capricorn", Widgets.sign(11, 23));
        assertEquals("Sagittarius", Widgets.sign(11, 21));
        assertEquals("Capricorn", Widgets.sign(0, 19));
        assertEquals("Aquarius", Widgets.sign(0, 20));
        assertEquals("Winter", Widgets.text("season", new GregorianCalendar(2026, 11, 23), true)[0]);
        assertEquals("Now", Widgets.text("weekend", new GregorianCalendar(2026, 11, 27), true)[0]);
        assertEquals("Horse", Widgets.text("animal", new GregorianCalendar(2026, 5, 1), true)[0]);
        assertFalse(Widgets.zones("Europe").isEmpty());
    }
}
