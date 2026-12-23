package app.glassdock;

import java.util.ArrayList;
import java.util.List;

/**
 * Where everything on one page of Settings lies: cards of rows, and grids of pictures. Knows nothing of drawing, so
 * the way the remote moves through a page can be tested without a TV.
 */
final class Pane {
    static final float ROW = 76, GAP = 22, HEAD = 58, INSET = 20;

    /** Entries that belong together, from {@code from} to the next group. */
    static final class Group {
        final int from;
        final String head;        // stands above the card
        final String side;        // stands inside the card, to the left of its pictures
        final float cellW, cellH; // 0: plain rows

        Group(int from, String head, String side, float cellW, float cellH) {
            this.from = from;
            this.head = head;
            this.side = side;
            this.cellW = cellW;
            this.cellH = cellH;
        }

        boolean grid() {
            return cellW > 0;
        }
    }

    final List<Group> groups;
    final float[][] at;      // left, top, width and height of every entry
    final float[][] cards;   // top and height of every group
    final float height;

    Pane(int entries, List<Group> groups, float width, float top) {
        this.groups = groups;
        at = new float[entries][];
        cards = new float[groups.size()][];
        float y = top;
        for (int g = 0; g < groups.size(); g++) {
            Group group = groups.get(g);
            int from = group.from, n = end(g) - from;
            if (n <= 0) {
                cards[g] = new float[]{y, 0};
                continue;
            }
            if (group.head != null) y += HEAD;
            float h;
            if (!group.grid()) {
                for (int i = 0; i < n; i++) at[from + i] = new float[]{0, y + i * ROW, width, ROW};
                h = n * ROW;
            } else {
                boolean beside = group.side != null;
                int cols = beside ? n : Math.max(1, (int) (width / group.cellW));
                float w = beside ? group.cellW : width / cols, x = beside ? width - INSET - n * w : 0;
                for (int i = 0; i < n; i++) at[from + i] = new float[]{x + i % cols * w, y + i / cols * group.cellH, w, group.cellH};
                h = (n + cols - 1) / cols * group.cellH;
            }
            cards[g] = new float[]{y, h};
            y += h + GAP;
        }
        height = y;
    }

    /** One past the last entry of a group. */
    int end(int g) {
        return g + 1 < groups.size() ? groups.get(g + 1).from : at.length;
    }

    /** The entry reached by one press; -1 when it leads out at the left. */
    int move(int from, int dx, int dy) {
        if (from < 0 || from >= at.length) return 0;
        float[] a = at[from];
        if (dx != 0) {
            int to = from + dx;
            if (to >= 0 && to < at.length && at[to][1] == a[1]) return to;
            return dx < 0 ? -1 : from;
        }
        int best = from;
        float nearY = Float.MAX_VALUE, nearX = Float.MAX_VALUE;
        for (int i = 0; i < at.length; i++) {
            float y = (at[i][1] - a[1]) * dy, x = Math.abs(at[i][0] - a[0]);
            if (y <= 0 || y > nearY || y == nearY && x >= nearX) continue;
            best = i;
            nearY = y;
            nearX = x;
        }
        return best;
    }

    /** How far to scroll so that an entry can be seen, starting from the present position. */
    float scroll(float now, int entry, float room) {
        float most = Math.max(0, height - room);
        if (entry <= 0 || entry >= at.length) return 0;
        float top = at[entry][1], bottom = top + at[entry][3];
        return Math.max(0, Math.min(most, Math.max(bottom + 70 - room, Math.min(top - 90, now))));
    }
}
