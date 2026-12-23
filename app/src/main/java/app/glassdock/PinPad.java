package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;

import java.util.function.Function;
import java.util.function.Supplier;

/** Asks for four digits, with the number keys of a remote or with the pad on the screen. */
final class PinPad extends Sheet {
    private static final String[] KEYS = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "Cancel", "0", "Delete"};
    private static final float W = 560, KEY_W = 148, KEY_H = 84, GAP = 14, TOP = 236;
    private final String title;
    /** Takes the four digits and gives back what is wrong with them, or null to close the pad. */
    private final Function<String, String> check;
    private String message, typed = "";
    private int at = 4;

    PinPad(Context c, boolean dark, Supplier<Bitmap> behind, String title, String message,
           Function<String, String> check) {
        super(c, dark, behind, W, TOP + 4 * (KEY_H + GAP) + 22, Gravity.CENTER, 0, 0);
        this.title = title;
        this.message = message;
        this.check = check;
    }

    @Override
    protected void move(int dx, int dy) {
        at = Logic.clamp(at % 3 + dx, 0, 2) + 3 * Logic.clamp(at / 3 + dy, 0, 3);
    }

    @Override
    protected void ok() {
        if (at == 9) dismiss();
        else if (at == 11) typed = typed.isEmpty() ? "" : typed.substring(0, typed.length() - 1);
        else digit(at == 10 ? 0 : at + 1);
    }

    @Override
    protected boolean digit(int n) {
        if (typed.length() >= Lock.DIGITS) return true;
        typed += n;
        if (typed.length() == Lock.DIGITS) later(() -> {   // let the last dot appear first
            String pin = typed;
            typed = "";
            String wrong = check.apply(pin);
            if (wrong == null) dismiss();
            else {
                message = wrong;
                refresh();
            }
        }, 120);
        return true;
    }

    /** The digits are never spoken, only how many there are. */
    @Override
    protected String describe() {
        return Text.t(title) + ". " + Text.t(message) + ". " + Text.t(KEYS[at]) + ", "
                + Text.t(typed.length() + " of " + Lock.DIGITS);
    }

    @Override
    protected void draw(Canvas c) {
        label(c, title, W / 2, 62, 31, bold, fg, Paint.Align.CENTER, W - 60);
        label(c, message, W / 2, 106, 23, regular, dim, Paint.Align.CENTER, W - 60);
        for (int i = 0; i < Lock.DIGITS; i++) {
            paint.setColor(i < typed.length() ? Look.accent : dark ? 0x40FFFFFF : 0x33000000);
            c.drawCircle(W / 2 + (i - (Lock.DIGITS - 1) / 2f) * 52, 168, 13, paint);
        }
        float left = (W - 3 * KEY_W - 2 * GAP) / 2;
        for (int i = 0; i < KEYS.length; i++) {
            float x = left + i % 3 * (KEY_W + GAP), y = TOP + i / 3 * (KEY_H + GAP);
            box(c, x, y, x + KEY_W, y + KEY_H, 26, i == at ? Look.accent : tile);
            boolean word = KEYS[i].length() > 1;
            label(c, KEYS[i], x + KEY_W / 2, y + (word ? 50 : 55), word ? 23 : 36, medium, i == at ? Look.ink : fg,
                    Paint.Align.CENTER, KEY_W - 16);
        }
    }
}
