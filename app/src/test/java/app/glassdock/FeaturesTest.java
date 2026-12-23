package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Stacks, desktops, backups, shortcuts, Screen Time, Kids mode and the weather. */
public class FeaturesTest {
    private static final String STACK = "stack:clock;city:Asia/Kolkata;note:4869";

    @Test public void stacksTakeTurns() {
        assertEquals("clock", Stacks.shown(STACK, 0, 5));
        assertEquals("clock", Stacks.shown(STACK, 4, 5));
        assertEquals("city:Asia/Kolkata", Stacks.shown(STACK, 5, 5));
        assertEquals("clock", Stacks.shown(STACK, 15, 5));
        assertEquals("clock", Stacks.shown(STACK, 7, 0));
        assertEquals("moon", Stacks.shown("moon", 99, 1));
        assertEquals("", Stacks.shown("stack:", 1, 1));
        assertEquals(Stacks.EVERY.length, Stacks.NAMES.length);
    }

    @Test public void stacksSurviveSavingAndJunk() {
        assertEquals(Arrays.asList(STACK, "moon"), Widgets.parse(STACK + ",moon"));
        for (String bad : new String[]{"stack:", "stack:clock", "stack:clock;nonsense", "stack:clock;clock", "stack:stack:clock;moon",
                "stack:;"}) assertFalse(bad, Widgets.valid(bad));
        assertEquals("Stack of 3 widgets", Widgets.name(STACK));
    }

    @Test public void widgetsMoveInAndOutOfStacks() {
        List<String> ids = Arrays.asList("clock", "moon", "date");
        List<String> one = Stacks.join(ids, 0, 2);
        assertEquals(Arrays.asList("stack:clock;date", "moon"), one);
        assertEquals(Arrays.asList("stack:moon;clock;date"), Stacks.join(one, 1, 0));
        assertEquals(Arrays.asList("clock", "date", "moon"), Stacks.apart(one, 0, 14));
        assertEquals(one, Stacks.apart(one, 0, 2));
        assertEquals(Arrays.asList("clock", "moon"), Stacks.without(one, "date"));
        assertEquals(Arrays.asList("moon"), Stacks.without(Arrays.asList("clock", "moon"), "clock"));
        assertEquals(Arrays.asList("clock", "date", "moon"), Stacks.flat(one));
        String full = "stack:day;week;year;month;moon;utc";
        assertEquals(Arrays.asList(full, "clock"), Stacks.join(Arrays.asList(full, "clock"), 0, 1));
        assertEquals(ids, Stacks.join(ids, 1, 1));
    }

    @Test public void theClockStyleReachesIntoStacks() {
        List<String> ids = Arrays.asList("stack:clock;date", "moon");
        assertEquals(0, Widgets.clockStyle(ids));
        List<String> digital = Widgets.withClock(ids, 1);
        assertEquals(1, Widgets.clockStyle(digital));
        assertFalse(Stacks.flat(digital).contains("clock"));
        assertEquals(1, Collections.frequency(Stacks.flat(Widgets.withClock(ids, 2)), "clock"));
    }

    @Test public void thereIsAlwaysADesktop() {
        for (String junk : new String[]{null, "", ",", "x:41", "0:41", "100:41", ":"}) {
            assertEquals(junk, 1, Spaces.parse(junk).size());
            assertEquals(1, Spaces.parse(junk).get(0).id);
        }
        List<Spaces.Space> list = Spaces.parse("1:,3:" + Widgets.hex("Kids, \u0ab0\u0aae\u0aa4") + ",3:41");
        assertEquals(2, list.size());
        assertEquals("Kids, \u0ab0\u0aae\u0aa4", Spaces.parse(Spaces.format(list)).get(1).name);
        assertEquals(2, Spaces.free(list));
        assertEquals("widgets", Spaces.key("widgets", 1));
        assertEquals("widgets@3", Spaces.key("widgets", 3));
        assertEquals(Spaces.MAX, Spaces.parse("1:,2:,3:,4:,5:,6:,7:,8:").size());
    }

    @Test public void aBackupBringsEverythingBackButThePin() {
        Map<String, Object> all = new HashMap<>();
        all.put("accent", 3);
        all.put("widgets", STACK);
        all.put("widgets@2", "moon");
        all.put("folders", "41:a+b");
        all.put("weather_city", "51.51;-0.13;Lon\\don\nline=2");
        all.put("key_red", "app=org.videolan.vlc");
        all.put("pin", "secret:hash");
        all.put("kids", 1);
        all.put("locked", Collections.singleton("a.b"));
        all.put("focus_until", 5L);
        String text = Backup.write(all);
        assertFalse(text.contains("secret") || text.contains("kids") || text.contains("locked"));
        Map<String, Object> back = Backup.read(text);
        for (String key : new String[]{"accent", "widgets", "widgets@2", "folders", "weather_city", "key_red"}) {
            assertEquals(key, all.get(key), back.get(key));
        }
        assertEquals(6, back.size());
    }

    @Test public void aDamagedBackupChangesNothingItShouldNot() {
        assertNull(Backup.read(null));
        assertNull(Backup.read(""));
        assertNull(Backup.read("accent=3"));
        String h = Backup.HEAD + "\r\n";
        assertTrue(Backup.read(h).isEmpty());
        for (String bad : new String[]{"accent=99", "accent=-1", "accent=x", "accent=99999999999", "kids=0", "pin=1:2", "locked=a",
                "=5", "widgets@0=clock", "widgets@123=clock", "key_other=Sleep", "dock_side=3"}) assertTrue(bad, Backup.read(h + bad).isEmpty());
        assertEquals(7, Backup.read(h + "accent=7\r\n").get("accent"));
    }

    @Test public void shortcutsSurviveSavingAndJunk() {
        Shortcut s = new Shortcut(2, "Movie: night, +1", "focus1", "volume=40", "app=org.videolan.vlc");
        List<Shortcut> back = Shortcut.parse(Shortcut.format(Collections.singletonList(s)));
        assertEquals("Movie: night, +1", back.get(0).name);
        assertEquals(s.steps, back.get(0).steps);
        assertEquals(1, Shortcut.free(back));
        for (String step : new String[]{"volume=101", "volume=", "sleep=0", "app=", "app=a b", "space=0", "x", "app=a;b"}) {
            assertFalse(step, Shortcut.valid(step));
        }
        assertTrue(Shortcut.parse("1::focus1,x:41:focus1,1:41").isEmpty());
        assertEquals(Arrays.asList("dark"), Shortcut.parse("1:41:dark+junk").get(0).steps);
        assertEquals(1, Shortcut.parse("1:41:,1:42:").size());
        assertEquals(Shortcut.PLAIN.length, Shortcut.NAMES.length);
        for (String step : Shortcut.PLAIN) assertTrue(Shortcut.valid(step));
    }

    @Test public void screenTimeAddsUp() {
        Map<String, Integer> day = Usage.parse("a.b=60,c=30,a.b=5,junk,=4,d=x");
        assertEquals(95, Usage.sum(day));
        assertEquals(day, Usage.parse(Usage.format(day)));
        assertEquals("0 min", Usage.length(0));
        assertEquals("Less than 1 min", Usage.length(59));
        assertEquals("59 min", Usage.length(3599));
        assertEquals("1 h", Usage.length(3600));
        assertEquals("2 h 5 min", Usage.length(7530));
        Calendar first = new GregorianCalendar(2027, Calendar.JANUARY, 1);
        assertEquals("20270101", Usage.day(first, 0));
        assertEquals("20261231", Usage.day(first, 1));
    }

    @Test public void theKidsLimitRunsOut() {
        assertEquals(Integer.MAX_VALUE, Kids.left(0, 99999, 0));
        assertEquals(1800, Kids.left(30, 0, 0));
        assertEquals(0, Kids.left(30, 1900, 0));
        assertEquals(800, Kids.left(30, 1900, 900));
        assertEquals(Kids.LIMITS.length, Kids.NAMES.length);
    }

    @Test public void weatherIsNamedAndPlacesAreChecked() {
        for (int code = 0; code < 100; code++) {
            assertFalse(Weather.name(code).isEmpty());
            assertTrue(Weather.kind(code) >= 0 && Weather.kind(code) <= 6);
        }
        assertEquals("Rain", Weather.name(63));
        assertEquals(4, Weather.kind(81));
        assertEquals(5, Weather.kind(86));
        assertEquals("21\u00b0", Weather.degrees(20.6, false));
        assertEquals("68\u00b0", Weather.degrees(20, true));
        assertEquals("0\u00b0", Weather.degrees(-0.3, false));
        assertEquals("St; Ives", Weather.city("50.21;-5.48;St; Ives")[2]);
        for (String bad : new String[]{null, "", "1;2;x", "50.21;-5.48;", "50.21&x=1;5.48;x"}) assertNull(bad, Weather.city(bad));
    }
}
