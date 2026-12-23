package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.service.notification.StatusBarNotification;
import android.text.format.DateFormat;
import android.view.Gravity;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** The list of notifications. OK opens one, Right clears it; the last line clears them all. */
final class NoticeCenter extends Sheet {
    private static final int SHOWN = 5;
    private static final float CARD = 124, GAP = 14, TOP = 92;
    private final Function<String, Bitmap> icon;
    private final Consumer<StatusBarNotification> open;
    private List<StatusBarNotification> list = Notices.list();
    private int at;

    NoticeCenter(Context c, boolean dark, Supplier<Bitmap> behind, Function<String, Bitmap> icon,
                 Consumer<StatusBarNotification> open) {
        super(c, dark, behind, 680, tall(Notices.count()), Gravity.TOP | Gravity.RIGHT, 28, 64);
        this.icon = icon;
        this.open = open;
    }

    private static float tall(int count) {
        return count == 0 ? 230 : TOP + Math.min(SHOWN, count) * (CARD + GAP) + 84;
    }

    @Override
    protected void update() {
        list = Notices.list();
        at = Logic.clamp(at, 0, list.size());
        if (height != tall(list.size())) size(tall(list.size()));
    }

    @Override
    protected void move(int dx, int dy) {
        if (dx > 0 && at < list.size()) Notices.clear(list.get(at));
        else at = Logic.clamp(at + dy, 0, list.size());
    }

    @Override
    protected void ok() {
        if (list.isEmpty()) dismiss();
        else if (at == list.size()) {
            for (StatusBarNotification n : new ArrayList<>(list)) Notices.clear(n);
        } else {
            StatusBarNotification n = list.get(at);
            dismiss();
            open.accept(n);
        }
    }

    @Override
    protected String describe() {
        if (list.isEmpty()) return Text.t("No notifications");
        if (at == list.size()) return Text.t("Clear all");
        return Notices.title(list.get(at)) + ". " + Notices.body(list.get(at));
    }

    @Override
    protected void draw(Canvas c) {
        label(c, "Notifications", 34, 60, 32, bold, fg, Paint.Align.LEFT, 0);
        if (list.isEmpty()) {
            label(c, "No notifications", width / 2, 150, 27, regular, dim, Paint.Align.CENTER, 0);
            return;
        }
        int rows = Math.min(SHOWN, list.size()), first = Logic.clamp(at - rows / 2, 0, list.size() - rows);
        for (int i = first; i < first + rows; i++) {
            StatusBarNotification n = list.get(i);
            float y = TOP + (i - first) * (CARD + GAP);
            boolean on = i == at;
            box(c, 24, y, width - 24, y + CARD, 30, on ? Look.accent : tile);
            Bitmap b = icon.apply(n.getPackageName());
            if (b != null) picture(c, b, 46, y + 28, 68, true);
            else Glyphs.draw(c, "Notifications", 46, y + 28, 68, 0xFFFFFFFF);
            int main = on ? Look.ink : fg, small = on ? Look.ink & 0xCCFFFFFF : dim;
            label(c, DateFormat.getTimeFormat(getContext()).format(new Date(n.getPostTime())), width - 48, y + 48, 20,
                    regular, small, Paint.Align.RIGHT, 0);
            label(c, Notices.title(n), 134, y + 52, 25, medium, main, Paint.Align.LEFT, width - 320);
            label(c, Notices.body(n), 134, y + 88, 22, regular, small, Paint.Align.LEFT, width - 190);
        }
        float y = height - 66;
        if (at == list.size()) box(c, width / 2 - 120, y, width / 2 + 120, y + 48, 24, Look.accent);
        label(c, "Clear all", width / 2, y + 33, 24, medium, at == list.size() ? Look.ink : dim, Paint.Align.CENTER, 0);
    }
}
