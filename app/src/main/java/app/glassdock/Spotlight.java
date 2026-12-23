package app.glassdock;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Search as on a Mac: one glass bar that grows with results while you type. The best hit comes first and is already
 * chosen, so the keyboard's Search key opens it. Up and Down choose another one once the keyboard is closed.
 */
final class Spotlight extends Dialog {
    static final int ROWS = 5;
    private static Spotlight open;

    /** One line of the results. */
    static final class Hit {
        final String label, kind;
        final Bitmap icon;
        final Runnable action;

        Hit(String label, String kind, Bitmap icon, Runnable action) {
            this.label = label;
            this.kind = kind;
            this.icon = icon;
            this.action = action;
        }
    }

    private final float dp;
    private final int fg, dim;
    private final boolean dark;
    private final EditText field;
    private final Results results;
    private final LinearLayout box;
    private final Function<String, List<Hit>> find;
    private List<Hit> hits = new ArrayList<>();
    private int at;

    Spotlight(Context c, boolean dark, Bitmap behind, Function<String, List<Hit>> find) {
        super(c, android.R.style.Theme_Translucent_NoTitleBar);
        this.dark = dark;
        this.find = find;
        dp = c.getResources().getDisplayMetrics().density;
        fg = dark ? 0xFFFFFFFF : 0xFF1C1C1E;
        dim = dark ? 0x99FFFFFF : 0x991C1C1E;
        box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(new Glass(behind));
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(16), 0, px(16), 0);
        bar.addView(new Magnifier(c), px(20), px(20));
        field = new EditText(c);
        field.setBackground(null);
        field.setPadding(px(10), 0, 0, 0);
        field.setHint(Text.t("Search"));
        field.setHintTextColor(dim);
        field.setTextColor(fg);
        field.setTextSize(20);
        field.setTypeface(c.getResources().getFont(R.font.inter_regular));
        field.setSingleLine();
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(Look.accent);
            cursor.setSize(px(2), 0);
            field.setTextCursorDrawable(cursor);
        }
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setOnKeyListener((v, code, e) -> key(code, e));
        field.setOnEditorActionListener((v, code, e) -> {
            // A hardware Enter arrives here too, but key() has already taken it.
            if (e == null) openHit();
            return true;
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refresh();
            }
        });
        bar.addView(field, new LinearLayout.LayoutParams(0, px(48), 1));
        box.addView(bar, new LinearLayout.LayoutParams(-1, px(48)));
        results = new Results(c);
        box.addView(results, new LinearLayout.LayoutParams(-1, 0));
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        getWindow().setLayout(px(420), WindowManager.LayoutParams.WRAP_CONTENT);
        // At the top, above the TV keyboard, which takes the lower half.
        getWindow().setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        WindowManager.LayoutParams where = getWindow().getAttributes();
        where.y = px(28);
        getWindow().setAttributes(where);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setDimAmount(0.2f);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        setContentView(box);
    }

    /** Begins with a text that came from somewhere else; its results are there at once. */
    Spotlight with(String text) {
        String line = text.replaceAll("\\s+", " ").trim();
        field.setText(line.length() > 60 ? line.substring(0, 60) : line);
        field.setSelection(field.length());
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        return this;
    }

    @Override
    protected void onStart() {
        super.onStart();
        open = this;
        field.requestFocus();
        box.setAlpha(0);
        box.setScaleX(0.96f);
        box.setScaleY(0.96f);
        box.animate().alpha(1).scaleX(1).scaleY(1).setDuration(160);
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

    private void refresh() {
        String text = field.getText().toString().trim();
        hits = text.isEmpty() ? new ArrayList<>() : find.apply(text);
        if (hits.size() > ROWS) hits = hits.subList(0, ROWS);
        at = 0;
        results.getLayoutParams().height = hits.isEmpty() ? 0 : px(hits.size() * Results.ROW + 9);
        results.requestLayout();
        speak();
    }

    private boolean key(int code, KeyEvent e) {
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        boolean up = code == KeyEvent.KEYCODE_DPAD_UP, down = code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (!ok && !up && !down) return false;
        if (ok) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) openHit();
        } else if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (up && at == 0) keyboard();
            else at = Logic.clamp(at + (up ? -1 : 1), 0, Math.max(0, hits.size() - 1));
            speak();
        }
        return true;
    }

    private void keyboard() {
        getContext().getSystemService(InputMethodManager.class).showSoftInput(field, 0);
    }

    private void openHit() {
        if (hits.isEmpty()) {
            keyboard();
            return;
        }
        Hit hit = hits.get(at);
        if (hit.action == null) return;   // a sum: the answer is already on screen
        dismiss();
        hit.action.run();
    }

    private void speak() {
        results.invalidate();
        if (hits.isEmpty()) return;
        Hit hit = hits.get(at);
        results.setContentDescription(hit.label + ", " + Text.t(hit.kind) + ", " + Text.t(at + 1 + " of " + hits.size()));
        results.announceForAccessibility(results.getContentDescription());
    }

    private int px(float v) {
        return Math.round(v * dp);
    }

    /** The frosted wallpaper exactly behind the panel, tinted, with a bright rim: glass. */
    private final class Glass extends Drawable {
        private final Bitmap behind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF r = new RectF();
        private final Path shape = new Path();
        private final int[] pos = new int[2];

        Glass(Bitmap behind) {
            this.behind = behind;
        }

        @Override
        public void draw(Canvas c) {
            r.set(getBounds());
            float radius = 24 * dp;
            shape.rewind();
            shape.addRoundRect(r, radius, radius, Path.Direction.CW);
            c.save();
            c.clipPath(shape);
            if (behind != null) {
                box.getLocationOnScreen(pos);
                View deco = box.getRootView();
                int w = deco.getResources().getDisplayMetrics().widthPixels;
                int h = deco.getResources().getDisplayMetrics().heightPixels;
                r.offset(-r.left - pos[0], -r.top - pos[1]);
                r.right = r.left + w;
                r.bottom = r.top + h;
                c.drawBitmap(behind, null, r, p);
            }
            c.drawColor(dark ? behind == null ? 0xF0242428 : 0xA6242428 : behind == null ? 0xF2F4F4F7 : 0xB8F6F6F9);
            c.restore();
            r.set(getBounds());
            r.inset(dp / 2, dp / 2);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp);
            p.setColor(dark ? 0x4DFFFFFF : 0xD9FFFFFF);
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

    private final class Magnifier extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Magnifier(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            float u = getWidth() / 20f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(2 * u);
            p.setColor(dim);
            c.drawCircle(8.2f * u, 8.2f * u, 6.2f * u, p);
            c.drawLine(13 * u, 13 * u, 18 * u, 18 * u, p);
        }
    }

    private final class Results extends View {
        static final int ROW = 38;
        private final TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF r = new RectF();
        private final Typeface regular, medium;

        Results(Context c) {
            super(c);
            regular = c.getResources().getFont(R.font.inter_regular);
            medium = c.getResources().getFont(R.font.inter_medium);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            p.setColor(dark ? 0x26FFFFFF : 0x1F000000);
            c.drawRect(16 * dp, 0, w - 16 * dp, dp, p);
            for (int i = 0; i < hits.size(); i++) {
                Hit hit = hits.get(i);
                float top = (2 + i * ROW) * dp, mid = top + ROW * dp / 2;
                boolean on = i == at;
                if (on) {
                    p.setColor(Look.accent);
                    r.set(8 * dp, top + dp, w - 8 * dp, top + (ROW - 1) * dp);
                    c.drawRoundRect(r, 12 * dp, 12 * dp, p);
                }
                float size = 26 * dp, left = 16 * dp;
                float pad = size * DockActivity.Icons.PAD / DockActivity.Icons.CORE;
                r.set(left - pad, mid - size / 2 - pad, left + size + pad, mid + size / 2 + pad);
                p.setColor(0xFF000000);
                if (hit.icon != null) c.drawBitmap(hit.icon, null, r, p);
                String kind = Text.t(hit.kind);
                text(c, kind, w - 20 * dp, mid, 12, regular, on ? 0xCCFFFFFF : dim, Paint.Align.RIGHT);
                float room = w - 20 * dp - p.measureText(kind) - 14 * dp - 52 * dp;
                p.setTextSize(15 * dp);
                p.setTypeface(medium);
                text(c, TextUtils.ellipsize(hit.label, p, room, TextUtils.TruncateAt.END).toString(), 52 * dp, mid, 15,
                        medium, on ? 0xFFFFFFFF : fg, Paint.Align.LEFT);
            }
        }

        private void text(Canvas c, String s, float x, float mid, float size, Typeface face, int color, Paint.Align a) {
            p.setTextSize(size * dp);
            p.setTypeface(face);
            p.setColor(color);
            p.setTextAlign(a);
            c.drawText(s, x, mid - (p.ascent() + p.descent()) / 2, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
    }
}
