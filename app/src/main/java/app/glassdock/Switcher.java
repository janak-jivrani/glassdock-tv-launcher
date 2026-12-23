package app.glassdock;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.Gravity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The apps opened last, newest first: the chosen one on a large card, the others as a slanted pile at its side.
 * Android does not show one app the windows of another, so a card carries the app's own banner instead.
 */
final class Switcher extends Sheet {
    static final int MAX = 8;
    private static final int CARD_W = 640, CARD_H = 360;
    private final List<DockActivity.App> apps;
    private final Consumer<DockActivity.App> choose;
    private final Supplier<Bitmap> behind;
    private final Map<String, Bitmap> cards = new HashMap<>();
    private final java.util.Set<String> plain = java.util.concurrent.ConcurrentHashMap.newKeySet();   // have no banner
    private final Camera camera = new Camera();
    private final Matrix tilt = new Matrix();
    private int at;
    private float place;

    Switcher(Context c, boolean dark, Supplier<Bitmap> behind, List<DockActivity.App> apps,
             Consumer<DockActivity.App> choose) {
        super(c, true, behind, 1920, 1080, Gravity.CENTER, 0, 0);
        this.apps = apps;
        this.choose = choose;
        this.behind = behind;
        bare();
        Thread draw = new Thread(() -> {
            for (DockActivity.App a : apps) {
                Bitmap card;
                try {
                    card = card(c.getPackageManager(), a);
                } catch (RuntimeException | OutOfMemoryError e) {
                    continue;   // the icon alone has to do
                }
                later(() -> {
                    cards.put(a.pkg, card);
                    refresh();
                }, 0);
            }
        }, "cards");
        draw.setPriority(Thread.NORM_PRIORITY - 1);
        draw.start();
    }

    /** The app's banner filling a rounded card, or its colours around its icon. */
    private Bitmap card(PackageManager pm, DockActivity.App a) {
        Drawable banner = null;
        try {
            banner = pm.getActivityBanner(a.component);
            if (banner == null) banner = pm.getApplicationBanner(a.pkg);
        } catch (PackageManager.NameNotFoundException gone) {
            // Shown without one.
        }
        Bitmap out = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Path shape = new Path();
        shape.addRoundRect(0, 0, CARD_W, CARD_H, 28, 28, Path.Direction.CW);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        c.clipPath(shape);
        if (banner != null) {
            c.drawColor(0xFF1C1C22);
            int w = banner.getIntrinsicWidth(), h = banner.getIntrinsicHeight();
            float k = w <= 0 || h <= 0 ? 0 : Math.max(CARD_W / (float) w, CARD_H / (float) h);
            int x = k == 0 ? CARD_W / 2 : Math.round(w * k / 2), y = k == 0 ? CARD_H / 2 : Math.round(h * k / 2);
            banner.setBounds(CARD_W / 2 - x, CARD_H / 2 - y, CARD_W / 2 + x, CARD_H / 2 + y);
            banner.draw(c);
        } else {
            plain.add(a.pkg);
            p.setShader(new LinearGradient(0, 0, 0, CARD_H, 0xFF4A4D5C, 0xFF24262F, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, CARD_W, CARD_H, p);
        }
        return out;
    }

    @Override
    protected void move(int dx, int dy) {
        at = Math.floorMod(at + dx + dy, apps.size());   // round and round, as on a keyboard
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

    private void card(Canvas c, DockActivity.App a, float left, float top, float w, int alpha) {
        float h = w * CARD_H / CARD_W, r = w * 28 / CARD_W;
        for (int i = 3; i > 0; i--) box(c, left - i * 3, top + i * 2, left + w + i * 3, top + h + i * 6, r + i * 3, 0x18000000);
        Bitmap b = cards.get(a.pkg);
        if (b == null) box(c, left, top, left + w, top + h, r, 0xFF2C2E38);
        else {
            rect.set(left, top, left + w, top + h);
            paint.setColor(0xFF000000);
            c.drawBitmap(b, null, rect, paint);
        }
        if (b == null || plain.contains(a.pkg)) {
            float s = h * 0.5f;
            picture(c, a.icon, left + (w - s) / 2, top + (h - s) / 2, s, true);
        }
        if (alpha > 0) box(c, left, top, left + w, top + h, r, alpha << 24);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2);
        paint.setColor(0x40FFFFFF);
        c.drawRoundRect(new RectF(left, top, left + w, top + h), r, r, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    @Override
    protected void draw(Canvas c) {
        place += (at - place) * 0.25f;
        if (Math.abs(at - place) < 0.01f) place = at;
        else later(this::refresh, 12);
        Bitmap soft = behind.get();
        if (soft != null) {
            rect.set(0, 0, 1920, 1080);
            paint.setColor(0xFF000000);
            c.drawBitmap(soft, null, rect, paint);
        }
        c.drawColor(soft == null ? 0xF0101218 : 0x73101218);
        // The pile: the others around the chosen one, turned towards it and smaller with every step away.
        for (int pass = apps.size() - 1; pass > 0; pass--) {
            for (int i = 0; i < apps.size(); i++) {
                float d = i - place;
                if (Math.round(Math.abs(d)) != pass || Math.abs(d) > 2.6f) continue;
                float w = 330 - 34 * (Math.abs(d) - 1), x = 290 - 24 * (Math.abs(d) - 1), y = 510 + d * 218;
                c.save();
                camera.save();
                camera.rotateY(24);
                camera.getMatrix(tilt);
                camera.restore();
                tilt.preTranslate(-x, -y);
                tilt.postTranslate(x, y);
                c.concat(tilt);
                card(c, apps.get(i), x - w / 2, y - w * 9 / 32, w, Math.round(26 * Math.abs(d)));
                c.restore();
            }
        }
        DockActivity.App a = apps.get(at);
        float in = 1 - Math.min(1, Math.abs(at - place)), w = 1040 + 60 * in, x = 1160;
        card(c, a, x - w / 2, 488 - w * 9 / 32, w, 0);
        picture(c, a.icon, x - 550, 836, 74, true);
        label(c, a.label, x - 452, 886, 40, medium, 0xFFFFFFFF, Paint.Align.LEFT, 700);
        label(c, at + 1 + " of " + apps.size(), x + 550, 884, 28, regular, 0xB3FFFFFF, Paint.Align.RIGHT, 300);
    }
}
