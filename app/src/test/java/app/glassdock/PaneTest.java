package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The pages of the Settings window. */
public class PaneTest {
    private static Pane.Group list(int from) {
        return new Pane.Group(from, null, null, 0, 0);
    }

    /** Two rows, three pictures beside a name, two rows, and seven wallpapers in rows of four. */
    private static Pane mixed() {
        return new Pane(14, Arrays.asList(list(0), new Pane.Group(2, "Theme", "Colour", 100, 90), list(5), list(5),
                new Pane.Group(7, "Pictures", null, 234, 176)), 936, 8);
    }

    @Test public void nothingOverlapsAndEverythingFits() {
        Pane p = mixed();
        for (int i = 0; i < p.at.length; i++) {
            float[] a = p.at[i];
            assertTrue("" + i, a[0] >= 0 && a[0] + a[2] <= 936.1f && a[1] >= 8 && a[1] + a[3] <= p.height);
            for (int j = 0; j < i; j++) {
                float[] b = p.at[j];
                assertTrue(i + " " + j, a[1] >= b[1] + b[3] || b[1] >= a[1] + a[3] || a[0] >= b[0] + b[2] || b[0] >= a[0] + a[2]);
            }
        }
        assertEquals(0, p.cards[2][1], 0);   // an empty group takes no room
    }

    @Test public void theRemoteReachesEverythingAndComesBack() {
        Pane p = mixed();
        Set<Integer> seen = new HashSet<>();
        List<Integer> next = new ArrayList<>(Arrays.asList(0));
        while (!next.isEmpty()) {
            int at = next.remove(0);
            if (at < 0 || !seen.add(at)) continue;
            for (int[] d : new int[][]{{-1, 0}, {1, 0}, {0, -1}, {0, 1}}) next.add(p.move(at, d[0], d[1]));
        }
        assertEquals(14, seen.size());
        for (int i = 0; i < 14; i++) {
            int at = i;
            for (int n = 0; n < 5 && at >= 0; n++) at = p.move(at, -1, 0);
            assertEquals("left leads to the sidebar from " + i, -1, at);
        }
        assertEquals(0, p.move(0, 0, -1));
        assertEquals(2, p.move(1, 0, 1));
        assertEquals(5, p.move(4, 0, 1));
        assertEquals(11, p.move(7, 0, 1));
        assertEquals(13, p.move(10, 0, 1));   // the last row is shorter
        assertEquals(10, p.move(10, 1, 0));
    }

    @Test public void theChosenEntryIsAlwaysInSight() {
        Pane p = mixed();
        for (float now : new float[]{0, 200, 5000}) for (int i = 0; i < p.at.length; i++) {
            float s = p.scroll(now, i, 400);
            assertTrue(i + " " + s, s >= 0 && s <= p.height - 400 && (i == 0 || p.at[i][1] >= s && p.at[i][1] + p.at[i][3] <= s + 400));
        }
        assertEquals(0, p.scroll(50, 3, 5000), 0);
    }

    @Test public void anEmptyPageIsHarmless() {
        Pane p = new Pane(0, new ArrayList<>(Arrays.asList(list(0))), 900, 8);
        assertEquals(0, p.move(0, 0, 1));
        assertEquals(0, p.scroll(9, 0, 100), 0);
    }
}
