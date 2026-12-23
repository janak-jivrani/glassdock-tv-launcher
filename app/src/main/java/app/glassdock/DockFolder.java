package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The apps of a folder that lies in the Dock, on a pane beside its icon. */
final class DockFolder extends Sheet {
    private static final float CELL = 184, HEAD = 74, PAD = 22;
    private static final int COLS = 4, ROWS = 3;
    private final String name;
    private final List<DockActivity.App> apps;
    private final Consumer<DockActivity.App> choose;
    private int at;

    static float wide(int n) {
        return 2 * PAD + Math.max(2, Math.min(COLS, n)) * CELL;
    }

    static float tall(int n) {
        return HEAD + PAD + Math.min(ROWS, (n + COLS - 1) / COLS) * CELL;
    }

    DockFolder(Context c, boolean dark, Supplier<Bitmap> behind, String name, List<DockActivity.App> apps, float x, float y,
               Consumer<DockActivity.App> choose) {
        super(c, dark, behind, wide(apps.size()), tall(apps.size()), Gravity.TOP | Gravity.LEFT, x, y);
        this.name = name;
        this.apps = apps;
        this.choose = choose;
    }

    @Override
    protected void move(int dx, int dy) {
        at = Math.max(0, Logic.grid(at, dx, dy, COLS, apps.size()));
    }

    @Override
    protected void ok() {
        dismiss();
        choose.accept(apps.get(at));
    }

    @Override
    protected String describe() {
        return apps.get(at).label + ", " + Text.t(at + 1 + " of " + apps.size());
    }

    @Override
    protected void draw(Canvas c) {
        label(c, name, width / 2, 50, 28, bold, fg, Paint.Align.CENTER, width - 60);
        int rows = (apps.size() + COLS - 1) / COLS, first = Logic.clamp(at / COLS - 1, 0, Math.max(0, rows - ROWS));
        for (int i = first * COLS; i < Math.min(apps.size(), (first + ROWS) * COLS); i++) {
            float x = PAD + i % COLS * CELL, y = HEAD + (i / COLS - first) * CELL;
            if (i == at) box(c, x + 6, y, x + CELL - 6, y + CELL - 8, 30, dark ? 0x3DFFFFFF : 0x8CFFFFFF);
            picture(c, apps.get(i).icon, x + (CELL - 104) / 2, y + 16, 104, true);
            label(c, apps.get(i).label, x + CELL / 2, y + 156, 22, i == at ? medium : regular, fg, Paint.Align.CENTER, CELL - 26);
        }
    }
}
