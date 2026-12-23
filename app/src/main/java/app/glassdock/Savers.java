package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.FrameLayout;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** What the screen saver shows. Everything in them moves, so nothing burns into the screen. */
final class Savers {
    static final String[] NAMES = {"GlassDock clock", "Flip clock", "Moving colours", "Photos", "Videos"};
    static final int PHOTOS = 3, VIDEOS = 4;

    private Savers() {
    }

    static int style(Context c) {
        return Logic.clamp(c.getSharedPreferences("dock_home", Context.MODE_PRIVATE).getInt("saver_style", 0), 0,
                NAMES.length - 1);
    }

    static View create(Context c) {
        int style = style(c);
        return style == 1 ? new Flip(c) : style == 2 ? new Colours(c) : style == PHOTOS ? new Slides(c)
                : style == VIDEOS && !Media.films(c).isEmpty() ? new Movies(c)
                : new SaverService.Clock(c);
    }

    static String time(Context c, Calendar now) {
        return DateFormat.format(DateFormat.is24HourFormat(c) ? "H:mm" : "h:mm", now).toString();
    }

    /** Two cards with the hour and the minute; the upper half folds down when a number changes. */
    static final class Flip extends View {
        private static final float CARD = 640, TALL = 620, GAP = 56;
        private static final long TURN = 620;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String[] now = {"", ""}, before = {"", ""};
        private final long[] turned = new long[2];

        Flip(Context c) {
            super(c);
            paint.setTypeface(getResources().getFont(R.font.inter_semibold));
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawColor(0xFF000000);
            Calendar cal = Calendar.getInstance();
            boolean day = DateFormat.is24HourFormat(getContext());
            String[] next = {DateFormat.format(day ? "HH" : "h", cal).toString(), DateFormat.format("mm", cal).toString()};
            long t = SystemClock.uptimeMillis();
            boolean moving = false;
            c.save();
            c.scale(getWidth() / 1920f, getHeight() / 1080f);
            double slow = SystemClock.elapsedRealtime() / 1000.0;
            c.translate(140 * (float) Math.sin(slow / 397), 120 * (float) Math.sin(slow / 283));
            for (int i = 0; i < 2; i++) {
                if (!next[i].equals(now[i])) {
                    before[i] = now[i].isEmpty() ? next[i] : now[i];
                    turned[i] = now[i].isEmpty() ? 0 : t;
                    now[i] = next[i];
                }
                float p = Math.min(1, (t - turned[i]) / (float) TURN);
                moving |= p < 1;
                card(c, 960 - CARD - GAP / 2 + i * (CARD + GAP), 230, before[i], now[i], p,
                        i == 0 && !day ? DateFormat.format("a", cal).toString().toUpperCase(Locale.getDefault()) : "");
            }
            c.restore();
            if (moving) postInvalidateOnAnimation();
            else postInvalidateDelayed(1000 - System.currentTimeMillis() % 1000 + 5);
        }

        private void card(Canvas c, float x, float y, String old, String fresh, float p, String half) {
            half(c, x, y, fresh, half, true, 1);
            half(c, x, y, old, half, false, 1);
            if (p < 0.5f) half(c, x, y, old, half, true, (float) Math.cos(p * Math.PI));
            else half(c, x, y, fresh, half, false, (float) -Math.cos(p * Math.PI));
            paint.setShader(null);
            paint.setColor(0xFF000000);
            c.drawRect(x, y + TALL / 2 - 4, x + CARD, y + TALL / 2 + 4, paint);
        }

        /** The upper or lower half of a card, folded towards the middle by {@code open}. */
        private void half(Canvas c, float x, float y, String s, String small, boolean upper, float open) {
            if (open <= 0) return;
            float mid = y + TALL / 2;
            c.save();
            c.scale(1, open, x, mid);
            c.clipRect(x, upper ? y : mid, x + CARD, upper ? mid : y + TALL);
            paint.setColor(0xFF000000);
            paint.setShader(new LinearGradient(0, y, 0, y + TALL, new int[]{0xFF2C2C30, 0xFF222226, 0xFF1A1A1D, 0xFF242428},
                    new float[]{0, 0.499f, 0.501f, 1}, Shader.TileMode.CLAMP));
            c.drawRoundRect(x, y, x + CARD, y + TALL, 72, 72, paint);
            paint.setShader(null);
            int light = Math.round(0xD8 * (0.45f + 0.55f * open));
            paint.setColor(0xFF000000 | light << 16 | light << 8 | light);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(430);
            c.drawText(s, x + CARD / 2, mid + 156, paint);
            paint.setTextSize(44);
            paint.setTextAlign(Paint.Align.LEFT);
            c.drawText(small, x + 44, y + TALL - 44, paint);
            c.restore();
        }
    }

    /** Large soft lights that drift through each other and slowly change colour. */
    static final class Colours extends View {
        private static final int[] TINTS = {0xFF3A5BFF, 0xFFB13BFF, 0xFFFF4F7B, 0xFFFF9A3C, 0xFF19C2B5, 0xFF2E8BFF};
        private final Paint paint = new Paint(Paint.DITHER_FLAG);
        private final Shader[] lights = new Shader[TINTS.length];
        private final Matrix at = new Matrix();

        Colours(Context c) {
            super(c);
            for (int i = 0; i < TINTS.length; i++) {
                int k = TINTS[i] & 0xFFFFFF;
                lights[i] = new RadialGradient(0, 0, 100, new int[]{k | 0xB3000000, k | 0x61000000, k | 0x1A000000, k},
                        new float[]{0, 0.4f, 0.75f, 1}, Shader.TileMode.CLAMP);
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawColor(0xFF14122E);
            double t = SystemClock.elapsedRealtime() / 1000.0;
            float w = getWidth(), h = getHeight();
            for (int i = 0; i < lights.length; i++) {
                float x = w * (0.5f + 0.48f * (float) Math.sin(t / (19 + 3.7 * i) + i * 2.1));
                float y = h * (0.5f + 0.5f * (float) Math.sin(t / (15 + 2.9 * i) + i * 1.3));
                float r = w * (0.44f + 0.09f * (float) Math.sin(t / (11 + 2.3 * i) + i));
                at.setScale(r / 100, r / 100);
                at.postTranslate(x, y);
                lights[i].setLocalMatrix(at);
                paint.setShader(lights[i]);
                paint.setAlpha(Math.round(255 * (0.72f + 0.28f * (float) Math.sin(t / (9 + i) + i * 1.7))));
                c.drawCircle(x, y, r, paint);
            }
            postInvalidateDelayed(25);   // slow movement needs no more than 30 or so pictures a second
        }
    }

    /** The owner's pictures, one after another, each growing slowly; the time sits in another corner each time. */
    static final class Slides extends View {
        private static final long STAY = 12_000, FADE = 1_600;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF to = new RectF();
        private Bitmap last, shown;
        private long since, step = System.currentTimeMillis() / STAY;
        private long lastSince;
        private boolean loading, empty, gone;
        private List<Object> list;

        Slides(Context c) {
            super(c);
        }

        private void load() {
            if (loading || empty || gone) return;
            loading = true;
            Context app = getContext().getApplicationContext();
            long at = ++step;
            new Thread(() -> {
                if (list == null) list = Photos.list(app);
                Bitmap b = Photos.at(app, list, at), gpu = b == null ? null : b.copy(Bitmap.Config.HARDWARE, false);
                if (gpu != null) b.recycle();
                Bitmap ready = gpu != null ? gpu : b;
                post(() -> {
                    loading = false;
                    empty = ready == null;
                    if (ready != null && !gone) {
                        last = shown;
                        lastSince = since;
                        shown = ready;
                        since = SystemClock.uptimeMillis();
                    }
                    invalidate();
                });
            }, "saver-photo").start();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            gone = true;
            last = shown = null;
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawColor(0xFF000000);
            long t = SystemClock.uptimeMillis();
            float in = shown == null ? 0 : Math.min(1, (t - since) / (float) FADE);
            if (in >= 1) last = null;
            if (last != null) picture(c, last, t - lastSince, 1);
            if (shown != null) picture(c, shown, t - since, in);
            if (shown == null || t - since > STAY) load();
            clock(c, in);
            if (shown != null) postInvalidateDelayed(in < 1 ? 0 : 25);
            else if (empty) postInvalidateDelayed(1000);
        }

        private void picture(Canvas c, Bitmap b, long age, float a) {
            float w = getWidth(), h = getHeight(), zoom = 1.02f + 0.05f * Math.min(1.3f, age / (float) STAY);
            float k = Math.max(w / b.getWidth(), h / b.getHeight()) * zoom, bw = b.getWidth() * k, bh = b.getHeight() * k;
            float top = (h - bh) * (bh > h * 1.3f ? 0.3f : 0.5f);   // of an upright picture, rather the upper part
            to.set((w - bw) / 2, top, (w + bw) / 2, top + bh);
            paint.setAlpha(Math.round(255 * a));
            c.drawBitmap(b, null, to, paint);
        }

        private void clock(Canvas c, float in) {
            c.save();
            c.scale(getWidth() / 1920f, getHeight() / 1080f);
            int corner = (int) (step % 4);
            boolean right = corner == 1 || corner == 2;
            float y = empty ? 300 + 480 * (float) Math.abs(Math.sin(SystemClock.elapsedRealtime() / 283_000.0))
                    : corner < 2 ? 980 : 170;
            paint.setTypeface(getResources().getFont(R.font.inter_semibold));
            paint.setTextAlign(right ? Paint.Align.RIGHT : Paint.Align.LEFT);
            paint.setTextSize(96);
            paint.setColor(0xFFFFFFFF);
            paint.setAlpha(Math.round(230 * (empty ? 1 : in)));
            paint.setShadowLayer(18, 0, 3, 0x99000000);
            c.drawText(time(getContext(), Calendar.getInstance()), right ? 1830 : 90, y, paint);
            paint.clearShadowLayer();
            c.restore();
        }
    }

    /** The owner's videos without sound, one after another, with the time in a corner. */
    static final class Movies extends FrameLayout {
        private final List<android.net.Uri> films;
        private final Film film;
        private int at, broken;

        Movies(Context c) {
            super(c);
            films = Media.films(c);
            setBackgroundColor(0xFF000000);
            film = new Film(c, true, true, () -> next(false), () -> next(true));
            addView(film);
            addView(new Corner(c));
            film.play(films.get(0));
        }

        private void next(boolean failed) {
            broken = failed ? broken + 1 : 0;
            if (broken >= films.size()) {   // none of them can be played
                removeAllViews();
                addView(new SaverService.Clock(getContext()));
                return;
            }
            at = (at + 1) % films.size();
            film.play(films.get(at));
        }
    }

    /** The time in one of the four corners, in another one every five minutes. */
    private static final class Corner extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Corner(Context c) {
            super(c);
            paint.setTypeface(getResources().getFont(R.font.inter_semibold));
            paint.setTextSize(84);
            paint.setColor(0xE6FFFFFF);
            paint.setShadowLayer(18, 0, 3, 0x99000000);
        }

        @Override
        protected void onDraw(Canvas c) {
            c.scale(getWidth() / 1920f, getHeight() / 1080f);
            int corner = (int) (System.currentTimeMillis() / 300_000 % 4);
            boolean right = corner == 1 || corner == 2;
            paint.setTextAlign(right ? Paint.Align.RIGHT : Paint.Align.LEFT);
            c.drawText(time(getContext(), Calendar.getInstance()), right ? 1830 : 90, corner < 2 ? 980 : 150, paint);
            postInvalidateDelayed(1000);
        }
    }
}
