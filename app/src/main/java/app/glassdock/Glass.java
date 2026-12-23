package app.glassdock;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;
import android.view.View;

import java.util.function.Supplier;

/** The frosted wallpaper exactly behind a window, tinted, with a bright rim. */
final class Glass extends Drawable {
    private final Supplier<Bitmap> behind;
    private final View on;
    private final float radius;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF r = new RectF();
    private final Path shape = new Path();
    private final int[] pos = new int[2];
    boolean dark;

    Glass(View on, Supplier<Bitmap> behind, boolean dark, float radius) {
        this.on = on;
        this.behind = behind;
        this.dark = dark;
        this.radius = radius;
    }

    @Override
    public void draw(Canvas c) {
        DisplayMetrics m = on.getResources().getDisplayMetrics();
        Bitmap b = behind.get();
        r.set(getBounds());
        shape.rewind();
        shape.addRoundRect(r, radius, radius, Path.Direction.CW);
        c.save();
        c.clipPath(shape);
        if (b != null) {
            on.getLocationOnScreen(pos);
            // Where the window will rest: while it springs open it is drawn once, yet still small.
            pos[0] -= Math.round(on.getPivotX() * (1 - on.getScaleX()));
            pos[1] -= Math.round(on.getPivotY() * (1 - on.getScaleY()));
            r.set(-pos[0], -pos[1], m.widthPixels - pos[0], m.heightPixels - pos[1]);
            c.drawBitmap(b, null, r, p);
        }
        c.drawColor(Look.tint(dark ? b == null ? 0xF0242428 : 0xA6242428 : b == null ? 0xF2F4F4F7 : 0xB8F6F6F9));
        c.restore();
        r.set(getBounds());
        r.inset(m.density / 2, m.density / 2);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(m.density);
        p.setColor(Look.contrast ? dark ? 0xFFFFFFFF : 0xFF3A3A3C : dark ? 0x4DFFFFFF : 0xD9FFFFFF);
        c.drawRoundRect(r, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF000000);
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
