package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Folders, the lock, the Dock's sizes and the colours. */
public class MacTest {
    @Test public void foldersSurviveSavingAndJunk() {
        List<Folders.Folder> list = Folders.parse(null);
        Folders.Folder movies = new Folders.Folder("Movies: \u0938\u093f\u0928\u0947\u092e\u093e, +1");
        Folders.put(list, "a.b", movies);
        Folders.put(list, "c.d", movies);
        list = Folders.parse(Folders.format(list));
        assertEquals(1, list.size());
        assertEquals("Movies: \u0938\u093f\u0928\u0947\u092e\u093e, +1", list.get(0).name);
        assertEquals(Arrays.asList("a.b", "c.d"), list.get(0).apps);
        for (String junk : new String[]{"", ",", ":", "zz:a", "41", "41:", ",,41:+", "4:a"}) {
            for (Folders.Folder f : Folders.parse(junk)) assertFalse(junk, f.apps.isEmpty());
        }
        assertEquals(1, Folders.parse("41:a+a,42:a").size());   // an app is in one folder only
    }

    @Test public void anAppMovesBetweenFoldersAndEmptyOnesGo() {
        List<Folders.Folder> list = Folders.parse("41:a+b,42:c");
        Folders.put(list, "c", list.get(0));
        assertEquals(1, list.size());
        assertEquals(list.get(0), Folders.of(list, "c"));
        for (String pkg : new String[]{"a", "b", "c"}) Folders.put(list, pkg, null);
        assertTrue(list.isEmpty());
        assertNull(Folders.of(list, "a"));
    }

    @Test public void onlyTheRightPinOpens() {
        byte[] salt = new byte[16];
        salt[3] = -7;
        String saved = Lock.hex(salt) + ":" + Lock.hash("0420", salt);
        assertFalse(saved.contains("0420"));
        assertTrue(Lock.matches(saved, "0420"));
        assertFalse(Lock.matches(saved, "0421"));
        assertFalse(Lock.matches("", "0420"));
        assertFalse(Lock.matches(":", ""));
    }

    @Test public void theDockAlwaysFits() {
        for (int side = 0; side < 3; side++) for (int n = 3; n <= Logic.MAX_DOCK + 3; n++) {
            for (float mag : new float[]{0, 0.36f, 0.72f}) for (float wish : new float[]{0.8f, 1, 1.2f}) {
                float s = Logic.dockScale(wish, n, mag, side), length = 0;
                assertTrue(s > 0.3f && s <= wish);
                for (int at = 0; at < n; at++) {
                    length = 26 + 44;
                    for (int i = 0; i < n; i++) length += 92 * (1 + mag * Math.exp(-(i - at) * (i - at) / 1.7)) + 16;
                    assertTrue(n + " " + side, length * s <= (side == 0 ? 1900 : 1000));
                }
            }
        }
    }

    @Test public void widgetsKeepClearOfADockAtTheSide() {
        for (int n = 1; n <= Logic.MAX_WIDGETS; n++) for (int i = 0; i < n; i++) {
            float[] left = Logic.widget(i, n, 1), right = Logic.widget(i, n, 2);
            assertTrue(left[0] >= 200 && left[0] + left[2] <= 1900);
            assertTrue(right[0] >= 20 && right[0] + right[2] <= 1720);
            assertTrue(left[1] >= 80 && left[1] + left[2] <= 900);
            assertArrayEquals(Logic.widget(i, n), Logic.widget(i, n, 0), 0);
        }
    }

    @Test public void widgetsStayOnTheScreenApartInEveryPlace() {
        for (int side = 0; side < 3; side++) for (int place = 0; place < 9; place++) for (float k : new float[]{0.6f, 0.8f, 1}) {
            for (int n = 1; n <= Logic.MAX_WIDGETS; n++) for (int i = 0; i < n; i++) {
                String at = side + " " + place + " " + k + " " + n + " " + i;
                float[] a = Logic.widget(i, n, side, place, k);
                assertTrue(at, a[2] > 90 && a[0] >= 40 && a[1] >= 80 && a[0] + a[2] <= 1880);
                assertTrue(at, a[1] + a[2] <= (side == 0 ? 850 : 1050));
                for (int j = 0; j < i; j++) {
                    float[] b = Logic.widget(j, n, side, place, k);
                    assertTrue(at, Math.abs(a[0] - b[0]) > a[2] || Math.abs(a[1] - b[1]) > a[2]);
                }
            }
        }
        for (int i = 0; i < 3; i++) assertArrayEquals(Logic.widget(i, 3), Logic.widget(i, 3, 0, 0, 1), 0.01f);
        assertTrue(Logic.widget(0, 1, 0, 1, 1)[0] < 100 && Logic.widget(0, 1, 0, 5, 1)[0] > 1400);
    }

    @Test public void theSkyChangesSmoothlyAllDay() {
        int[] before = Wallpapers.sky(0);
        for (int m = 5; m <= 1440; m += 5) {
            int[] sky = Wallpapers.sky(m / 60.0);
            for (int k = 0; k < 4; k++) for (int shift = 0; shift < 24; shift += 8) {
                assertTrue(m + "", Math.abs((sky[k] >> shift & 255) - (before[k] >> shift & 255)) < 16);
                assertEquals(255, sky[k] >>> 24);
            }
            before = sky;
        }
        assertArrayEquals(Wallpapers.sky(0), Wallpapers.sky(24));
    }

    @Test public void ownPicturesFollowTheDay() {
        List<String> files = Arrays.asList("01 Dubai.jpg", "02 Tahoe Day.jpg", "03 Tahoe Morning.jpg", "04 Tahoe Evening.jpg",
                "05 Tahoe Night.jpg", "06 Goa Day.jpg", "Bay Day.jpg", "Bay Evening.jpg", "Bay Night.jpg");
        assertEquals("Golden Gate Day", Wallpapers.title("07 Golden Gate Day.jpg"));
        assertEquals(Arrays.asList("Tahoe", "Bay"), Wallpapers.sets(files));
        for (double h = 0; h < 24; h += 0.5) for (String s : Wallpapers.sets(files)) assertNotNull(Wallpapers.pick(files, s, h));
        assertEquals("03 Tahoe Morning.jpg", Wallpapers.pick(files, "Tahoe", 7));
        assertEquals("Bay Day.jpg", Wallpapers.pick(files, "Bay", 7));
        List<String> pair = Arrays.asList("1 Sonoma.jpg", "1 Sonoma Dark.jpg", "2 Mac.jpg");
        assertEquals("1 Sonoma Dark.jpg", Wallpapers.night(pair, "1 Sonoma.jpg"));
        assertEquals("2 Mac.jpg", Wallpapers.night(pair, "2 Mac.jpg"));
        assertTrue(Wallpapers.isNight(pair, "1 Sonoma Dark.jpg") && !Wallpapers.isNight(pair, "1 Sonoma.jpg"));
        assertEquals("05 Tahoe Night.jpg", Wallpapers.pick(files, "Tahoe", 23));
    }

    @Test public void textOnEveryAccentCanBeRead() {
        assertEquals(Look.NAMES.length, Look.COLOURS.length);
        assertEquals(0xFFFFFFFF, Look.inkOn(Look.COLOURS[0]));
        assertEquals(0xFF1C1C1E, Look.inkOn(0xFFFFC600));
    }
}
