package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;

import java.util.function.Supplier;

/** Mission Control: all desktops at once. OK opens one; holding OK offers to move, rename or remove it. */
final class Mission extends Sheet {
    interface Host {
        int count();

        int most();

        int current();

        String name(int i);

        /** Draws a desktop into a frame that is 16 wide and 9 high. */
        void picture(Canvas c, int i, float x, float y, float w);

        void open(int i);

        void add();

        void swap(int i, int j);

        void rename(int i);

        /** The first desktop stays: the others fall back to its settings. */
        boolean removable(int i);

        void remove(int i);
    }

    private static final String[] DOES = {"Move", "Rename", "Remove"};
    private final Host host;
    private final Supplier<Bitmap> behind;
    private int at, act = -1;   // act: the chosen one of the three actions, -1 while they are hidden
    private boolean lifted;

    Mission(Context c, Supplier<Bitmap> behind, Host host, int at) {
        super(c, true, behind, 1920, 1080, Gravity.CENTER, 0, 0);
        this.host = host;
        this.behind = behind;
        this.at = Logic.clamp(at, 0, host.count() - 1);
        bare();
    }

    /** The desktops and, while there is room for one, the tile that adds one. */
    private int tiles() {
        return host.count() + (host.count() < host.most() ? 1 : 0);
    }

    private int cols() {
        int n = tiles();
        return n <= 3 ? n : (n + 1) / 2;
    }

    private int acts() {
        return host.removable(at) ? 3 : 2;
    }

    @Override
    protected void move(int dx, int dy) {
        if (act >= 0) {
            act = Logic.clamp(act + dx, 0, acts() - 1);
            return;
        }
        int to = Logic.grid(at, dx, dy, cols(), lifted ? host.count() : tiles());
        if (to < 0 || to == at) return;
        if (lifted) host.swap(at, to);
        at = to;
    }

    @Override
    protected void ok() {
        if (lifted) lifted = false;
        else if (act == 0) {
            act = -1;
            lifted = true;
        } else if (act == 1) {
            dismiss();
            host.rename(at);
        } else if (act == 2) {
            host.remove(at);
            act = -1;
            at = Math.min(at, host.count() - 1);
        } else if (at == host.count()) host.add();
        else {
            dismiss();
            host.open(at);
        }
    }

    @Override
    protected boolean hold() {
        if (at < host.count() && !lifted) act = act < 0 ? 0 : -1;
        return true;
    }

    @Override
    public void onBackPressed() {
        if (act < 0 && !lifted) super.onBackPressed();
        act = -1;
        lifted = false;
        refresh();
    }

    @Override
    protected String describe() {
        if (act >= 0) return Text.t(DOES[act]) + ", " + Text.t(act + 1 + " of " + acts());
        if (at == host.count()) return Text.t("Add a desktop");
        return Text.t(host.name(at)) + (at == host.current() ? ", " + Text.t("In use") : "") + ", " + Text.t(at + 1 + " of " + host.count());
    }

    @Override
    protected void draw(Canvas c) {
        Bitmap soft = behind.get();
        if (soft != null) {
            rect.set(0, 0, 1920, 1080);
            paint.setColor(0xFF000000);
            c.drawBitmap(soft, null, rect, paint);
        }
        c.drawColor(soft == null ? 0xF0101218 : 0x80101218);
        int n = tiles(), cols = cols(), rows = (n + cols - 1) / cols;
        float w = Math.min(rows == 1 ? 620 : 520, (1760 - (cols - 1) * 48f) / cols), h = w * 9 / 16, step = h + 132;
        float top = 520 - rows * step / 2 + 20;
        label(c, "Mission Control", 960, 78, 36, bold, 0xFFFFFFFF, Paint.Align.CENTER, 0);
        for (int i = 0; i < n; i++) {
            int inRow = Math.min(cols, n - i / cols * cols);
            float x = 960 - (inRow * w + (inRow - 1) * 48) / 2 + i % cols * (w + 48), y = top + i / cols * step;
            boolean on = i == at;
            float grow = on && lifted ? 14 : 0;
            if (on) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(7);
                paint.setColor(Look.accent);
                c.drawRoundRect(x - 9 - grow, y - 9 - grow, x + w + 9 + grow, y + h + 9 + grow, 34, 34, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            if (i == host.count()) {
                box(c, x, y, x + w, y + h, 26, 0x33FFFFFF);
                Glyphs.symbol(c, "Add a desktop", x + w / 2 - 44, y + h / 2 - 44, 88, 0xE6FFFFFF);
            } else host.picture(c, i, x - grow, y - grow * 9 / 16, w + 2 * grow);
            float mid = x + w / 2, low = y + h + 48;
            if (on && act >= 0) {
                int acts = acts();
                float part = Math.min(170, (w + 40) / acts), from = mid - acts * part / 2;
                for (int k = 0; k < acts; k++) {
                    box(c, from + k * part + 5, low - 32, from + (k + 1) * part - 5, low + 18, 25, k == act ? Look.accent : 0x40FFFFFF);
                    label(c, DOES[k], from + (k + 0.5f) * part, low + 2, 24, medium, k == act ? Look.ink : 0xFFFFFFFF, Paint.Align.CENTER, part - 24);
                }
            } else {
                String name = i == host.count() ? "Add a desktop" : host.name(i);
                label(c, name, mid, low, 27, on ? bold : medium, on ? 0xFFFFFFFF : 0xCCFFFFFF, Paint.Align.CENTER, w);
                if (i == host.current()) box(c, mid - 5, low + 18, mid + 5, low + 28, 5, 0xFFFFFFFF);
            }
        }
        label(c, lifted ? "Arrows move it, OK puts it down" : "Hold OK for more", 960, 1030, 25, regular, 0xB3FFFFFF, Paint.Align.CENTER, 0);
    }
}
