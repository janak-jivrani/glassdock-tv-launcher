package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.service.dreams.DreamService;
import android.text.format.DateFormat;
import android.view.View;

import java.util.Calendar;
import java.util.Locale;

/** The screen saver: the dimmed wallpaper with a large clock that wanders slowly, so nothing burns in. */
public class SaverService extends DreamService {
    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        Text.load(this);
        setInteractive(false);
        setFullscreen(true);
        setContentView(new Clock(this));
    }

    static final class Clock extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private volatile Bitmap wallpaper;

        Clock(Context c) {
            super(c);
            new Thread(() -> {
                try {
                    Bitmap b = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888);
                    Wallpapers.draw(c, new Canvas(b), Wallpapers.choice(c), true);
                    Bitmap gpu = b.copy(Bitmap.Config.HARDWARE, false);
                    if (gpu != null) b.recycle();
                    wallpaper = gpu != null ? gpu : b;
                    postInvalidate();
                } catch (OutOfMemoryError e) {
                    // A black background will do.
                }
            }, "saver-wallpaper").start();
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawColor(0xFF000000);
            c.save();
            c.scale(getWidth() / 1920f, getHeight() / 1080f);
            paint.setTextAlign(Paint.Align.LEFT);
            if (wallpaper != null) {
                paint.setAlpha(120);
                c.drawBitmap(wallpaper, 0, 0, paint);
            }
            Calendar now = Calendar.getInstance();
            String time = DateFormat.format(DateFormat.is24HourFormat(getContext()) ? "H:mm" : "h:mm", now).toString();
            String date = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEE d MMMM"), now)
                    .toString();
            // Two slow waves of unequal length: the path takes hours to repeat and moves about a dot a second.
            double t = SystemClock.elapsedRealtime() / 1000.0;
            float x = 960 + 380 * (float) Math.sin(t / 397), y = 560 + 230 * (float) Math.sin(t / 283);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(getResources().getFont(R.font.inter_medium));
            paint.setColor(0xD9FFFFFF);
            paint.setTextSize(48);
            c.drawText(date, x, y - 230, paint);
            paint.setTypeface(getResources().getFont(R.font.inter_semibold));
            paint.setTextSize(270);
            c.drawText(time, x, y, paint);
            c.restore();
            postInvalidateDelayed(1000);
        }
    }
}
