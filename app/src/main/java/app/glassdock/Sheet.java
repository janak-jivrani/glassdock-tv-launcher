package app.glassdock;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.function.Supplier;

/**
 * A glass window drawn by one view, on the same 1920 x 1080 canvas as the home screen. Control Center, the app
 * switcher, notifications and About are such windows; only one is open at a time.
 */
abstract class Sheet extends Dialog {
    private static Sheet open;

    protected final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    protected final RectF rect = new RectF();
    protected final Typeface regular, medium, bold;
    protected boolean dark;
    protected int fg, dim, tile;
    protected final float width;
    protected float height;
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float unit;
    private final Glass glass;
    private final Panel panel;
    private String spoken = "";
    private final boolean corner;   // grows out of the menu bar instead of its own centre

    Sheet(Context c, boolean dark, Supplier<Bitmap> behind, float width, float height, int gravity, float x, float y) {
        super(c, android.R.style.Theme_Translucent_NoTitleBar);
        this.width = width;
        this.height = height;
        unit = c.getResources().getDisplayMetrics().widthPixels / 1920f;
        regular = c.getResources().getFont(R.font.inter_regular);
        medium = c.getResources().getFont(R.font.inter_medium);
        bold = c.getResources().getFont(R.font.inter_semibold);
        panel = new Panel(c);
        glass = new Glass(panel, behind, dark, 40 * unit);
        panel.setBackground(glass);
        setDark(dark);
        WindowManager.LayoutParams at = getWindow().getAttributes();
        at.gravity = gravity;
        at.x = Math.round(x * unit);
        at.y = Math.round(y * unit);
        getWindow().setAttributes(at);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setDimAmount(0.25f);
        getWindow().setWindowAnimations(R.style.Sheet);
        corner = gravity == (android.view.Gravity.TOP | android.view.Gravity.RIGHT);
        setContentView(panel);
        size(height);
    }

    /** Without a pane of glass, for a window that paints its whole background itself. */
    protected final void bare() {
        panel.setBackground(null);
    }

    protected final void setDark(boolean dark) {
        this.dark = dark;
        glass.dark = dark;
        fg = dark ? 0xFFFFFFFF : 0xFF1C1C1E;
        dim = Look.contrast ? dark ? 0xF0FFFFFF : 0xF01C1C1E : dark ? 0xB3FFFFFF : 0xB31C1C1E;
        tile = dark ? 0x24FFFFFF : Look.solid ? 0xFFFFFFFF : 0x80FFFFFF;
        panel.invalidate();
    }

    protected final void size(float height) {
        this.height = height;
        getWindow().setLayout(Math.round(width * unit), Math.round(height * unit));
        panel.requestLayout();
        panel.invalidate();
    }

    /** Draws the contents again and tells a screen reader what is chosen now. */
    protected final void refresh() {
        panel.invalidate();
        String now = describe();
        if (now.equals(spoken)) return;
        if (!spoken.isEmpty()) Sounds.tick();
        spoken = now;
        panel.setContentDescription(now);
        panel.announceForAccessibility(now);
    }

    protected final void later(Runnable r, long ms) {
        panel.postDelayed(r, ms);
    }

    protected abstract void draw(Canvas c);

    /** Left, Right, Up and Down, one step at a time. */
    protected abstract void move(int dx, int dy);

    protected abstract void ok();

    protected abstract String describe();

    @Override
    protected void onStart() {
        super.onStart();
        if (open != null && open != this) open.dismiss();
        open = this;
        panel.requestFocus();
        panel.setAlpha(0);
        panel.setPivotX(width * unit * (corner ? 1 : 0.5f));
        panel.setPivotY(corner ? 0 : height * unit / 2);
        float from = Look.still ? 1 : corner ? 0.7f : 0.88f;
        panel.setScaleX(from);
        panel.setScaleY(from);
        panel.animate().alpha(1).scaleX(1).scaleY(1).setDuration(300)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2.4f));
        refresh();
    }

    @Override
    protected void onStop() {
        if (open == this) open = null;
        super.onStop();
    }

    static boolean isOpen() {
        return open != null;
    }

    static void closeOpen() {
        if (open != null) open.dismiss();
    }

    /** What is shown has changed somewhere else, for example a song or a notification. */
    static void changed() {
        if (open != null) {
            open.update();
            open.refresh();
        }
    }

    protected void update() {
    }

    /** OK was held, or Menu pressed; false when the window has no use for it. */
    protected boolean hold() {
        return false;
    }

    /** Play or Pause on the remote; false when the window has no use for it. */
    protected boolean play() {
        return false;
    }

    /** A number key of the remote; false when the window has no use for it. */
    protected boolean digit(int n) {
        return false;
    }

    protected final void label(Canvas c, String s, float x, float y, float size, Typeface face, int colour,
                               Paint.Align align, float room) {
        text.setTypeface(face);
        text.setTextSize(size * Look.text);
        text.setColor(colour);
        text.setTextAlign(align);
        s = Text.t(s);
        c.drawText(room > 0 ? TextUtils.ellipsize(s, text, room, TextUtils.TruncateAt.END).toString() : s, x, y, text);
    }

    protected final void box(Canvas c, float left, float top, float right, float bottom, float radius, int colour) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(colour);
        c.drawRoundRect(left, top, right, bottom, radius, radius, paint);
    }

    protected final void picture(Canvas c, Bitmap b, float left, float top, float size, boolean appIcon) {
        if (b == null) return;
        float pad = appIcon ? size * DockActivity.Icons.PAD / DockActivity.Icons.CORE : 0;
        rect.set(left - pad, top - pad, left + size + pad, top + size + pad);
        paint.setColor(0xFF000000);
        c.drawBitmap(b, null, rect, paint);
    }

    private final class Panel extends View {
        private boolean pressed;

        Panel(Context c) {
            super(c);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setDefaultFocusHighlightEnabled(false);
        }

        @Override
        protected void onDraw(Canvas c) {
            c.save();
            c.scale(unit, unit);
            Sheet.this.draw(c);
            c.restore();
        }

        private boolean isOk(int code) {
            return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            if (isOk(code)) {
                if (e.getRepeatCount() == 0) pressed = true;
                else if (pressed && e.isLongPress() && Sheet.this.hold()) {
                    pressed = false;   // letting go does nothing more
                    refresh();
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_MENU && e.getRepeatCount() == 0 && Sheet.this.hold()
                    || (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_SPACE) && e.getRepeatCount() == 0
                    && Sheet.this.play()) {
                refresh();
                return true;
            }
            int n = code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9 ? code - KeyEvent.KEYCODE_0
                    : code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9
                    ? code - KeyEvent.KEYCODE_NUMPAD_0 : -1;
            if (n >= 0 && e.getRepeatCount() == 0 && digit(n)) {
                refresh();
                return true;
            }
            int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
            if (dx == 0 && dy == 0) return super.onKeyDown(code, e);
            Sheet.this.move(dx, dy);
            refresh();
            return true;
        }

        /** Acts on release, so that the home screen below does not get the second half of the key press. */
        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
            if (!isOk(code)) return super.onKeyUp(code, e);
            if (pressed && !e.isCanceled()) press();
            pressed = false;
            return true;
        }

        private void press() {
            Sounds.pop();
            Sheet.this.ok();
            if (isShowing()) refresh();
        }

        @Override
        public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (action != android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) {
                return super.performAccessibilityAction(action, arguments);
            }
            press();
            return true;
        }
    }
}
