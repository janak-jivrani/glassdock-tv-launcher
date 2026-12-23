package app.glassdock;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.List;
import java.util.function.IntConsumer;

/** One picture or video over the whole screen. Left and Right go to the next; in a paused video they wind. */
final class QuickLook extends Dialog {
    private static QuickLook open;
    private final List<Media.Item> items;
    private final IntConsumer closed;
    private final FrameLayout root;
    private final Cover cover;
    private Film film;
    private Bitmap shown;
    private int at;
    private long since = android.os.SystemClock.uptimeMillis();
    private boolean broken, loading;

    /** {@code closed} is told which one was seen last. */
    QuickLook(Context c, List<Media.Item> items, int at, IntConsumer closed) {
        super(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        this.items = items;
        this.at = at;
        this.closed = closed;
        root = new FrameLayout(c);
        cover = new Cover(c);
        root.addView(cover);
        setContentView(root);
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF000000));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    static void closeOpen() {
        if (open != null) open.dismiss();
    }

    @Override
    protected void onStart() {
        super.onStart();
        open = this;
        cover.requestFocus();
        load();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (open == this) open = null;
        root.removeAllViews();   // ends the player
        shown = null;
        closed.accept(at);
    }

    private void load() {
        Media.Item i = items.get(at);
        since = android.os.SystemClock.uptimeMillis();
        broken = false;
        shown = null;
        if (film != null) root.removeView(film);
        film = null;
        cover.setContentDescription(i.name + ", " + Text.t(at + 1 + " of " + items.size()));
        cover.announceForAccessibility(cover.getContentDescription());
        cover.invalidate();
        if (i.video) {
            loading = false;
            film = new Film(getContext(), false, false, () -> {
                if (film != null && !film.paused()) film.play(i.uri);
            }, () -> {
                broken = true;
                cover.invalidate();
            });
            root.addView(film, 0);
            film.play(i.uri);
            return;
        }
        loading = true;
        Context app = getContext().getApplicationContext();
        new Thread(() -> {
            Bitmap b = Photos.read(app, i.uri, 1920, 1080);
            cover.post(() -> {
                if (!isShowing() || items.get(at) != i) return;   // already further on
                loading = false;
                broken = b == null;
                shown = b;
                cover.invalidate();
            });
        }, "quick-look").start();
    }

    private final class Cover extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF to = new RectF();
        private final Typeface medium = getResources().getFont(R.font.inter_medium);

        Cover(Context c) {
            super(c);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setDefaultFocusHighlightEnabled(false);
        }

        private void words(Canvas c, String s, float x, float y, float size, Paint.Align align, float room) {
            text.setTypeface(medium);
            text.setTextSize(size);
            text.setTextAlign(align);
            text.setColor(0xFFFFFFFF);
            text.setShadowLayer(10, 0, 2, 0x99000000);
            c.drawText(TextUtils.ellipsize(Text.t(s), text, room, TextUtils.TruncateAt.END).toString(), x, y, text);
        }

        @Override
        protected void onDraw(Canvas c) {
            c.save();
            c.scale(getWidth() / 1920f, getHeight() / 1080f);
            Media.Item i = items.get(at);
            if (shown != null) {
                float k = Math.min(1920f / shown.getWidth(), 1080f / shown.getHeight()), w = shown.getWidth() * k / 2, h = shown.getHeight() * k / 2;
                to.set(960 - w, 540 - h, 960 + w, 540 + h);
                c.drawBitmap(shown, null, to, paint);
            }
            if (broken) words(c, "Can't open this", 960, 550, 40, Paint.Align.CENTER, 1600);
            else if (loading) postInvalidateDelayed(100);
            boolean still = film != null && film.paused();
            long age = android.os.SystemClock.uptimeMillis() - since;
            if (age < 3500 || still || broken) {   // the names go away by themselves
                words(c, i.name, 60, 1020, 32, Paint.Align.LEFT, 1300);
                words(c, at + 1 + " of " + items.size(), 1860, 1020, 28, Paint.Align.RIGHT, 400);
                if (still) Glyphs.symbol(c, "Start now", 900, 480, 120, 0xE6FFFFFF);
                if (film != null) {
                    paint.setColor(0x59FFFFFF);
                    c.drawRoundRect(60, 958, 1860, 966, 4, 4, paint);
                    paint.setColor(0xFFFFFFFF);
                    c.drawRoundRect(60, 958, 60 + 1800 * film.place(), 966, 4, 4, paint);
                    postInvalidateDelayed(250);
                } else postInvalidateDelayed(3520 - Math.min(3500, age));
            }
            c.restore();
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || code == KeyEvent.KEYCODE_SPACE || code == KeyEvent.KEYCODE_BUTTON_A;
            if (dx == 0 && !ok) {
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    since = android.os.SystemClock.uptimeMillis();
                    invalidate();
                    return true;
                }
                return super.onKeyDown(code, e);
            }
            since = android.os.SystemClock.uptimeMillis();
            if (dx != 0 && film != null && film.paused()) film.seek(10 * dx);
            else if (dx != 0) {
                int to = Logic.clamp(at + dx, 0, items.size() - 1);
                if (to != at) {
                    at = to;
                    load();
                }
            } else if (film != null && e.getRepeatCount() == 0) film.toggle();
            invalidate();
            return true;
        }
    }
}
