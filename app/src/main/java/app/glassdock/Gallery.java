package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;

import java.util.List;
import java.util.function.Supplier;

/** All widgets as they will look, group by group. OK puts one on the screen or takes it off. */
final class Gallery extends Sheet {
    interface Host {
        void preview(Canvas c, String id, float x, float y, float size);

        boolean shown(String id);

        /** False when the screen is full. */
        boolean toggle(String id);

        String count();

        void back();
    }

    private static final float W = 1600, H = 972, SIDE = 360, HEAD = 88, CELL_W = 302, CELL_H = 288, SIZE = 226;
    private static final int COLS = 4, ROWS = 3;
    private final Host host;
    private int group, at = -1;   // -1: the remote is in the list of groups
    private boolean full;

    Gallery(Context c, boolean dark, Supplier<Bitmap> behind, Host host) {
        super(c, dark, behind, W, H, Gravity.CENTER, 0, 0);
        this.host = host;
    }

    @Override
    protected void onStart() {
        super.onStart();
        later(this::tick, 1000);
    }

    /** The clocks in the previews go on. */
    private void tick() {
        if (!isShowing()) return;
        refresh();
        later(this::tick, 1000);
    }

    private List<String> ids() {
        return Widgets.inGroup(group);
    }

    @Override
    protected void move(int dx, int dy) {
        full = false;
        int n = ids().size();
        if (at < 0) {
            if (dx > 0) at = 0;
            else group = Logic.clamp(group + dy, 0, Widgets.GROUPS.length - 1);
        } else if (dx < 0 && at % COLS == 0) at = -1;
        else if (dx != 0) at = Logic.clamp(at + dx, at / COLS * COLS, Math.min(n - 1, at / COLS * COLS + COLS - 1));
        else if (dy < 0) at = at < COLS ? at : at - COLS;
        else if (at / COLS < (n - 1) / COLS) at = Math.min(n - 1, at + COLS);
    }

    @Override
    protected void ok() {
        if (at < 0) at = 0;
        else full = !host.toggle(ids().get(at));
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
        host.back();
    }

    @Override
    protected String describe() {
        if (full) return Text.t("No room left");
        if (at < 0) return Text.t(Widgets.GROUPS[group]) + ", " + Text.t(group + 1 + " of " + Widgets.GROUPS.length);
        String id = ids().get(at);
        return Text.t(Widgets.name(id)) + (host.shown(id) ? ", " + Text.t("selected") : "") + ", "
                + Text.t(at + 1 + " of " + ids().size());
    }

    @Override
    protected void draw(Canvas c) {
        box(c, 16, 16, SIDE - 12, H - 16, 28, tile);
        label(c, "Widgets", 48, 74, 34, bold, fg, Paint.Align.LEFT, SIDE - 80);
        for (int i = 0; i < Widgets.GROUPS.length; i++) {
            float y = 104 + i * 74;
            boolean on = i == group;
            if (on) box(c, 30, y, SIDE - 26, y + 66, 20, at < 0 ? Look.accent : dark ? 0x33FFFFFF : 0x1F000000);
            Glyphs.draw(c, Widgets.GROUPS[i], 44, y + 11, 44, 0xFFFFFFFF);
            label(c, Widgets.GROUPS[i], 104, y + 43, 27, on ? medium : regular, on && at < 0 ? Look.ink : fg,
                    Paint.Align.LEFT, SIDE - 140);
        }
        float left = SIDE + 14;
        label(c, full ? "No room left" : Widgets.GROUPS[group], left + 14, 62, 32, bold, fg, Paint.Align.LEFT, 700);
        label(c, host.count(), W - 40, 60, 26, regular, dim, Paint.Align.RIGHT, 460);
        List<String> ids = ids();
        int rows = (ids.size() + COLS - 1) / COLS, first = Logic.clamp(Math.max(at, 0) / COLS - 1, 0, Math.max(0, rows - ROWS));
        for (int i = first * COLS; i < Math.min(ids.size(), (first + ROWS) * COLS); i++) {
            String id = ids.get(i);
            float x = left + i % COLS * CELL_W + (CELL_W - SIZE) / 2, y = HEAD + (i / COLS - first) * CELL_H + 8;
            host.preview(c, id, x, y, SIZE);
            if (i == at) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(6);
                paint.setColor(Look.accent);
                c.drawRoundRect(x - 6, y - 6, x + SIZE + 6, y + SIZE + 6, 48, 48, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            boolean shown = host.shown(id);
            if (shown || i == at) {
                paint.setColor(shown ? 0xFF34C759 : Look.accent);
                c.drawCircle(x + 14, y + 14, 21, paint);
                label(c, shown ? "\u2713" : "+", x + 14, y + (shown ? 23 : 25), shown ? 26 : 34, bold,
                        shown ? 0xFFFFFFFF : Look.ink, Paint.Align.CENTER, 0);
            }
            label(c, Widgets.name(id), x + SIZE / 2, y + SIZE + 38, 24, i == at ? medium : regular, fg,
                    Paint.Align.CENTER, CELL_W - 24);
        }
    }
}
