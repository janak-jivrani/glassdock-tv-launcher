package app.glassdock;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.function.Consumer;

/** A desktop-style alert: icon, bold title, small message, a field, and pill buttons side by side. */
final class MacAlert extends Dialog {
    private final LinearLayout box;
    private final float dp;
    private final int fg, dim, fill;
    private final Typeface regular, medium, semibold;
    private View first;
    private static MacAlert open;

    MacAlert(Context c, boolean dark, String title, String message) {
        super(c, android.R.style.Theme_Translucent_NoTitleBar);
        dp = c.getResources().getDisplayMetrics().density;
        fg = dark ? 0xFFFFFFFF : 0xFF1C1C1E;
        dim = dark ? 0xB3FFFFFF : 0xB31C1C1E;
        fill = dark ? 0x26FFFFFF : 0x14000000;
        regular = c.getResources().getFont(R.font.inter_regular);
        medium = c.getResources().getFont(R.font.inter_medium);
        semibold = c.getResources().getFont(R.font.inter_semibold);
        box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(px(20), px(20), px(20), px(18));
        GradientDrawable glass = round(dark ? 0xF02A2A2E : 0xF2F4F4F7, 26);
        glass.setStroke(px(1), dark ? 0x40FFFFFF : 0xCCFFFFFF);
        box.setBackground(glass);
        ImageView icon = new ImageView(c);
        icon.setImageResource(R.drawable.icon);
        add(icon, px(44), px(44), 0);
        add(text(title, 16, semibold, fg), -1, -2, 10);
        if (!message.isEmpty()) add(text(message, 12, regular, dim), -1, -2, 4);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        getWindow().setLayout(px(300), WindowManager.LayoutParams.WRAP_CONTENT);
        getWindow().setGravity(Gravity.CENTER);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setDimAmount(0.35f);
        setContentView(box);
    }

    private int px(float v) {
        return Math.round(v * dp);
    }

    private GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius * dp);
        return d;
    }

    private TextView text(String s, float size, Typeface face, int color) {
        TextView t = new TextView(getContext());
        t.setText(Text.t(s));
        t.setTextSize(size);
        t.setTypeface(face);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private void add(View v, int w, int h, float top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.topMargin = px(top);
        box.addView(v, lp);
    }

    /** Cancel on the left, the action on the right, as on a desktop. */
    private View buttons(String action, Runnable then) {
        return buttons("Cancel", null, action, then);
    }

    private View buttons(String other, Runnable otherwise, String action, Runnable then) {
        LinearLayout row = new LinearLayout(getContext());
        TextView cancel = button(other, otherwise), ok = button(action, then);
        row.addView(cancel, new LinearLayout.LayoutParams(0, px(34), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(34), 1);
        lp.leftMargin = px(8);
        row.addView(ok, lp);
        add(row, -1, -2, 16);
        return ok;
    }

    private TextView button(String label, Runnable then) {
        TextView b = text(label, 13, medium, fg);
        b.setId(View.generateViewId());
        StateListDrawable back = new StateListDrawable();
        back.addState(new int[]{android.R.attr.state_focused}, round(0xFF0A84FF, 17));
        back.addState(new int[0], round(fill, 17));
        b.setBackground(back);
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnFocusChangeListener((v, on) -> b.setTextColor(on ? 0xFFFFFFFF : fg));
        b.setOnClickListener(v -> {
            dismiss();
            if (then != null) then.run();
        });
        return b;
    }

    /** Only a message; the action button has the focus. */
    void tell(String other, Runnable otherwise, String action, Runnable then) {
        first = buttons(other, otherwise, action, then);
        show();
    }

    void askText(String hint, String action, Consumer<String> then) {
        EditText field = new EditText(getContext());
        field.setHint(Text.t(hint));
        field.setHintTextColor(dim);
        field.setTextColor(fg);
        field.setTypeface(regular);
        field.setTextSize(13);
        field.setSingleLine();
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(90)});
        field.setPadding(px(12), 0, px(12), 0);
        GradientDrawable ring = round(fill, 9);
        ring.setStroke(px(2), 0xFF0A84FF);
        StateListDrawable back = new StateListDrawable();
        back.addState(new int[]{android.R.attr.state_focused}, ring);
        back.addState(new int[0], round(fill, 9));
        field.setBackground(back);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        add(field, -1, px(34), 14);
        View ok = buttons(action, () -> then.accept(field.getText().toString()));
        field.setNextFocusDownId(ok.getId());   // otherwise Down lands on Cancel
        field.setOnEditorActionListener((v, code, e) -> {
            if (isShowing()) ok.performClick();
            return true;
        });
        // The TV keyboard takes the lower half: stand above it instead of being squeezed by it.
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        getWindow().setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        WindowManager.LayoutParams at = getWindow().getAttributes();
        at.y = px(48);
        getWindow().setAttributes(at);
        first = field;
        show();
    }

    /** Gives back the day as yyyy-mm-dd. */
    void askDay(String action, Consumer<String> then) {
        DayField field = new DayField(getContext());
        add(field, -1, px(64), 12);
        View ok = buttons(action, () -> then.accept(String.format(Locale.ROOT, "%04d-%02d-%02d",
                field.day.get(Calendar.YEAR), field.day.get(Calendar.MONTH) + 1,
                field.day.get(Calendar.DAY_OF_MONTH))));
        field.setOnClickListener(v -> ok.requestFocus());
        first = field;
        show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        open = this;
        if (first != null) first.requestFocus();
    }

    @Override
    protected void onStop() {
        if (open == this) open = null;
        super.onStop();
    }

    static boolean isOpen() {
        return open != null;
    }

    /** Closes the alert on screen, if any: another screen is coming to the front. */
    static void closeOpen() {
        if (open != null) open.dismiss();
    }

    /** A notification banner as a view of its own, for showing over other apps. */
    static View banner(Context c, String title, String message) {
        float dp = c.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Math.round(16 * dp), Math.round(11 * dp), Math.round(16 * dp), Math.round(12 * dp));
        GradientDrawable back = new GradientDrawable();
        back.setColor(0xF02A2A2E);
        back.setCornerRadius(18 * dp);
        back.setStroke(Math.round(dp), 0x40FFFFFF);
        box.setBackground(back);
        String[] lines = {title, message};
        for (int i = 0; i < 2; i++) {
            TextView t = new TextView(c);
            t.setText(Text.t(lines[i]));
            t.setTextSize(i == 0 ? 14 : 12);
            t.setTextColor(i == 0 ? 0xFFFFFFFF : 0xB3FFFFFF);
            t.setTypeface(c.getResources().getFont(i == 0 ? R.font.inter_semibold : R.font.inter_regular));
            box.addView(t);
        }
        return box;
    }

    /** Day, month and year side by side: Left and Right choose one, Up and Down change it, OK moves on. */
    private final class DayField extends View {
        final Calendar day = new GregorianCalendar();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final int[] parts = {Calendar.DAY_OF_MONTH, Calendar.MONTH, Calendar.YEAR};
        private int at;

        DayField(Context c) {
            super(c);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);
            describe();
        }

        /** For screen readers: the whole date, spoken again whenever it changes. */
        private void describe() {
            String date = java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL).format(day.getTime());
            setContentDescription(date);
            announceForAccessibility(date);
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            int by = code == KeyEvent.KEYCODE_DPAD_UP ? 1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? -1 : 0;
            if (by != 0) {
                // Adding, not setting, keeps the day real: 31 January plus a month is the last of February.
                day.add(parts[at], by);
                if (day.get(Calendar.YEAR) < 1900) day.set(Calendar.YEAR, 1900);
                if (day.get(Calendar.YEAR) > 2999) day.set(Calendar.YEAR, 2999);
            } else if (code == KeyEvent.KEYCODE_DPAD_LEFT) at = Math.max(0, at - 1);
            else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) at = Math.min(2, at + 1);
            else return super.onKeyDown(code, e);
            describe();
            invalidate();
            return true;
        }

        @Override
        protected void onFocusChanged(boolean on, int direction, android.graphics.Rect from) {
            super.onFocusChanged(on, direction, from);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float gap = px(8), w = (getWidth() - 2 * gap) / 3, h = getHeight();
            String[] shown = {String.valueOf(day.get(Calendar.DAY_OF_MONTH)),
                    android.text.format.DateFormat.format("MMM", day).toString(),
                    String.valueOf(day.get(Calendar.YEAR))};
            for (int i = 0; i < 3; i++) {
                boolean on = isFocused() && i == at;
                r.set(i * (w + gap), px(14), i * (w + gap) + w, h - px(14));
                p.setColor(on ? 0xFF0A84FF : fill);
                c.drawRoundRect(r, px(9), px(9), p);
                p.setTypeface(medium);
                p.setTextSize(px(16));
                p.setTextAlign(Paint.Align.CENTER);
                p.setColor(on ? 0xFFFFFFFF : fg);
                c.drawText(shown[i], r.centerX(), r.centerY() + px(6), p);
                if (on) {
                    p.setTextSize(px(9));
                    p.setColor(dim);
                    c.drawText("\u25B2", r.centerX(), px(10), p);
                    c.drawText("\u25BC", r.centerX(), h - px(3), p);
                }
            }
        }
    }
}
