package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.format.DateFormat;
import android.view.Gravity;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** The last seven days as bars, and the apps of the chosen day. Left and Right change the day. */
final class ScreenTime extends Sheet {
    private static final float W = 1080, H = 850;
    private static final int DAYS = 7, ROWS = 5;
    private final Function<String, DockActivity.App> app;
    private final List<Map<String, Integer>> days = new ArrayList<>();
    private int ago;

    ScreenTime(Context c, boolean dark, Supplier<Bitmap> behind, Function<String, DockActivity.App> app) {
        super(c, dark, behind, W, H, Gravity.CENTER, 0, 0);
        this.app = app;
        for (int i = 0; i < DAYS; i++) days.add(Usage.read(c, i));
    }

    @Override
    protected void move(int dx, int dy) {
        ago = Logic.clamp(ago - dx, 0, DAYS - 1);
    }

    @Override
    protected void ok() {
        dismiss();
    }

    private String day(int back, String pattern) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_MONTH, -back);
        return DateFormat.format(pattern, c).toString();
    }

    private String title() {
        return ago == 0 ? Text.t("Today") : ago == 1 ? Text.t("Yesterday") : day(ago, "EEEE d MMMM");
    }

    @Override
    protected String describe() {
        return title() + ", " + Text.t(Usage.length(Usage.sum(days.get(ago))));
    }

    @Override
    protected void draw(Canvas c) {
        Map<String, Integer> today = days.get(ago);
        label(c, "Screen Time", 48, 70, 34, bold, fg, Paint.Align.LEFT, 500);
        label(c, title(), 48, 122, 26, regular, dim, Paint.Align.LEFT, 500);
        label(c, Usage.length(Usage.sum(today)), W - 48, 108, 52, medium, fg, Paint.Align.RIGHT, 500);
        box(c, 36, 150, W - 36, 420, 32, tile);
        int most = 3600;
        for (Map<String, Integer> d : days) most = Math.max(most, Usage.sum(d));
        float step = (W - 72) / DAYS;
        for (int i = 0; i < DAYS; i++) {
            int back = DAYS - 1 - i, sum = Usage.sum(days.get(back));
            float x = 36 + step * (i + 0.5f), high = 170f * sum / most;
            boolean on = back == ago;
            box(c, x - 26, 366 - Math.max(6, high), x + 26, 366, 10, on ? Look.accent : dark ? 0x4DFFFFFF : 0x3D000000);
            label(c, day(back, "EEE"), x, 402, 22, on ? medium : regular, on ? fg : dim, Paint.Align.CENTER, step);
        }
        List<Map.Entry<String, Integer>> apps = new ArrayList<>(today.entrySet());
        apps.sort((a, b) -> b.getValue() - a.getValue());
        if (apps.isEmpty()) label(c, "Nothing was watched", W / 2, 630, 28, regular, dim, Paint.Align.CENTER, W - 100);
        for (int i = 0; i < Math.min(ROWS, apps.size()); i++) {
            float y = 442 + i * 76;
            DockActivity.App a = app.apply(apps.get(i).getKey());
            int seconds = apps.get(i).getValue();
            if (a != null) picture(c, a.icon, 52, y + 6, 54, true);
            label(c, a == null ? apps.get(i).getKey() : a.label, 130, y + 32, 26, medium, fg, Paint.Align.LEFT, 560);
            label(c, Usage.length(seconds), W - 52, y + 32, 24, regular, dim, Paint.Align.RIGHT, 300);
            float room = W - 52 - 130;
            box(c, 130, y + 46, 130 + room, y + 54, 4, dark ? 0x24FFFFFF : 0x1F000000);
            box(c, 130, y + 46, 130 + Math.max(8, room * seconds / apps.get(0).getValue()), y + 54, 4, Look.accent);
        }
    }
}
