package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Gravity;

import java.util.function.Supplier;

/** The privacy policy in short, and the way to its full text for a phone: few TVs have a browser. */
final class Policy extends Sheet {
    static final String SITE = "github.com/janak-jivrani/glassdock-tv-launcher", PAGE = "/blob/play-store/PRIVACY.md";
    static final String ADDRESS = "https://" + SITE + PAGE;
    static final String[] SHORT = {"No accounts, no adverts and no tracking.", "Your apps, pictures and settings stay on this TV.",
            "Only the weather goes online, once you choose a city.", "What you send from your phone stays in your home network.",
            "For the full text, point your phone's camera at the code."};

    private static final float W = 1480, H = 780, LEFT = 70, CODE = 460, TOP = 134, RIGHT = LEFT + CODE + 80;
    private final boolean[][] code = Qr.of(ADDRESS);
    private final TextPaint words = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    Policy(Context c, boolean dark, Supplier<Bitmap> behind) {
        super(c, dark, behind, W, H, Gravity.CENTER, 0, 0);
    }

    @Override
    protected void move(int dx, int dy) {
    }

    @Override
    protected void ok() {
        dismiss();
    }

    @Override
    protected String describe() {
        StringBuilder out = new StringBuilder(Text.t("Privacy policy")).append(". ");
        for (String s : SHORT) out.append(Text.t(s)).append(' ');
        return out + ADDRESS + ". " + Text.t("Done");
    }

    @Override
    protected void draw(Canvas c) {
        label(c, "Privacy policy", LEFT, 84, 40, bold, fg, Paint.Align.LEFT, 0);
        box(c, LEFT, TOP, LEFT + CODE, TOP + CODE, 40, 0xFFFFFFFF);
        int n = code.length;
        float cell = (float) Math.floor((CODE - 56) / n), from = (CODE - cell * n) / 2;
        paint.setColor(0xFF000000);
        paint.setAntiAlias(false);   // no light lines between the squares
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (code[y][x]) {
            float px = LEFT + from + x * cell, py = TOP + from + y * cell;
            c.drawRect(px, py, px + cell, py + cell, paint);
        }
        paint.setAntiAlias(true);
        label(c, SITE, LEFT + CODE / 2, TOP + CODE + 42, 19, regular, dim, Paint.Align.CENTER, CODE + 60);
        label(c, PAGE, LEFT + CODE / 2, TOP + CODE + 70, 19, regular, dim, Paint.Align.CENTER, CODE + 60);
        words.setTypeface(regular);
        words.setTextSize(27 * Look.text);
        words.setColor(fg);
        float y = TOP;
        for (String s : SHORT) {
            String t = Text.t(s);
            StaticLayout lines = StaticLayout.Builder.obtain(t, 0, t.length(), words, (int) (W - RIGHT - 60 - 36)).build();
            box(c, RIGHT, y + 12 * Look.text, RIGHT + 12, y + 12 * Look.text + 12, 6, Look.accent);
            c.save();
            c.translate(RIGHT + 36, y);
            lines.draw(c);
            c.restore();
            y += lines.getHeight() + 24;
        }
        box(c, W - 232, H - 104, W - 60, H - 44, 30, Look.accent);
        label(c, "Done", W - 146, H - 65, 25, medium, Look.ink, Paint.Align.CENTER, 148);
    }
}
