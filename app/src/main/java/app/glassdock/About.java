package app.glassdock;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.view.Gravity;

import java.util.Locale;
import java.util.function.Supplier;

/** The small window that says what this TV is. */
final class About extends Sheet {
    static final String LOVE = "Built with \u2764\uFE0F in India by", MAKER = "Janakkumar Thakkar", HOUSE = "@ ZETRIXWEB INFOTECH LLP";
    private final Supplier<Bitmap> wallpaper;
    private final Runnable more;
    private final String[][] rows;

    About(Context c, boolean dark, Supplier<Bitmap> behind, Runnable more) {
        super(c, dark, behind, 620, 900, Gravity.CENTER, 0, 0);
        wallpaper = behind;
        this.more = more;
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        String version = "";
        try {
            version = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ourselves) {
            // Cannot happen.
        }
        String chip = Build.VERSION.SDK_INT >= 31 && !Build.SOC_MODEL.equals(Build.UNKNOWN) ? Build.SOC_MODEL : Build.HARDWARE;
        String storage = "";
        try {
            storage = gigabytes(new StatFs(Environment.getDataDirectory().getPath()).getTotalBytes());
        } catch (IllegalArgumentException unreadable) {
            // The row stays empty.
        }
        rows = new String[][]{{"Processor", chip}, {"Memory", gigabytes(m.totalMem)}, {"Storage", storage},
                {"Android", Build.VERSION.RELEASE}, {"GlassDock", version}};
    }

    private static String gigabytes(long bytes) {
        return String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9);
    }

    @Override
    protected void move(int dx, int dy) {
    }

    @Override
    protected void ok() {
        dismiss();
        more.run();
    }

    @Override
    protected String describe() {
        StringBuilder out = new StringBuilder(Build.MODEL);
        for (String[] row : rows) out.append(". ").append(Text.t(row[0])).append(' ').append(row[1]);
        return out + ". " + Text.t(LOVE) + " " + MAKER + " " + HOUSE + ". " + Text.t("More info\u2026");
    }

    @Override
    protected void draw(Canvas c) {
        int[] lights = {0xFFFF5F57, 0xFFFEBC2E, 0xFF28C840};
        for (int i = 0; i < 3; i++) {
            paint.setColor(lights[i]);
            c.drawCircle(36 + i * 32, 36, 10, paint);
        }
        box(c, 170, 84, 450, 246, 16, 0xFF1C1C1E);
        Bitmap b = wallpaper.get();
        if (b != null) {
            rect.set(180, 94, 440, 236);
            c.drawBitmap(b, null, rect, paint);
        }
        box(c, 236, 250, 384, 258, 4, dark ? 0xFF8E8E93 : 0xFF6E6E73);
        label(c, Build.MODEL, 310, 330, 40, bold, fg, Paint.Align.CENTER, 560);
        label(c, Build.MANUFACTURER, 310, 368, 25, regular, dim, Paint.Align.CENTER, 560);
        for (int i = 0; i < rows.length; i++) {
            float y = 436 + i * 44;
            label(c, rows[i][0], 290, y, 25, medium, fg, Paint.Align.RIGHT, 250);
            label(c, rows[i][1], 314, y, 25, regular, dim, Paint.Align.LEFT, 280);
        }
        box(c, 200, 686, 420, 742, 28, Look.accent);
        label(c, "More info\u2026", 310, 723, 25, medium, Look.ink, Paint.Align.CENTER, 200);
        label(c, LOVE, 310, 794, 21, regular, dim, Paint.Align.CENTER, 560);
        label(c, MAKER, 310, 832, 28, bold, fg, Paint.Align.CENTER, 560);
        label(c, HOUSE, 310, 864, 21, medium, dim, Paint.Align.CENTER, 560);
    }
}
