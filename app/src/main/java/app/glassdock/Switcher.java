package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The apps opened last, in one row of large icons, newest first. */
final class Switcher extends Sheet {
    static final int MAX = 8;
    private static final float CELL = 184, PAD = 30;
    private final List<DockActivity.App> apps;
    private final Consumer<DockActivity.App> choose;
    private int at;

    Switcher(Context c, boolean dark, Supplier<Bitmap> behind, List<DockActivity.App> apps,
             Consumer<DockActivity.App> choose) {
        super(c, dark, behind, Math.max(420, apps.size() * CELL + 2 * PAD), 286, Gravity.CENTER, 0, 0);
        this.apps = apps;
        this.choose = choose;
    }

    @Override
    protected void move(int dx, int dy) {
        at = Math.floorMod(at + dx, apps.size());   // round and round, as on a keyboard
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
        float left = (width - apps.size() * CELL) / 2;
        for (int i = 0; i < apps.size(); i++) {
            float x = left + i * CELL;
            if (i == at) box(c, x + 6, PAD, x + CELL - 6, PAD + CELL - 12, 38, dark ? 0x40FFFFFF : 0x2E000000);
            picture(c, apps.get(i).icon, x + 24, PAD + 18, CELL - 48, true);
        }
        label(c, apps.get(at).label, width / 2, 248, 28, medium, fg, Paint.Align.CENTER, width - 60);
    }
}
