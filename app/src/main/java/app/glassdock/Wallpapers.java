package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.io.File;

/** Wallpapers painted in code, so they cost no download. Each has a light and a dark version. */
final class Wallpapers {
    static final String[] IDS = {"hills", "dunes", "forest", "ocean", "blossom", "graphite", "aurora", "sunset",
            "lagoon", "berry"};
    static final String[] NAMES = {"Hills", "Dunes", "Forest", "Ocean", "Blossom", "Graphite", "Aurora", "Sunset",
            "Lagoon", "Berry"};
    /** Sky top, sky bottom, farthest and nearest layer; light, then dark. The last four are soft glows instead. */
    private static final int[][][] COLOURS = {
            {{0xFF8FC7F5, 0xFFFFE9D6, 0xFFF3C3CC, 0xFF3F72D0}, {0xFF0D0A26, 0xFFB8506F, 0xFFC14F8F, 0xFF150A36}},
            {{0xFFBFE0F2, 0xFFFFF1D9, 0xFFF6D9A8, 0xFFC27A3E}, {0xFF10142E, 0xFF8A4B3C, 0xFF9C5A3A, 0xFF24130F}},
            {{0xFFCDE9EE, 0xFFF4F6DC, 0xFFB9D9A6, 0xFF2F7A56}, {0xFF07161C, 0xFF1F5A55, 0xFF2D6B52, 0xFF07201A}},
            {{0xFFB7E3FA, 0xFFE9F8FF, 0xFF9ADCEB, 0xFF1668A8}, {0xFF050B22, 0xFF14486E, 0xFF1B5F86, 0xFF04122B}},
            {{0xFFFFDCE8, 0xFFFFF4EC, 0xFFFFC3D4, 0xFFD4688F}, {0xFF1D0A1E, 0xFF7B3458, 0xFF8E3C67, 0xFF260C22}},
            {{0xFFE9EBEF, 0xFFF9F9FB, 0xFFD3D7DE, 0xFF7C8593}, {0xFF0B0C10, 0xFF33363F, 0xFF3E424D, 0xFF0E0F14}},
            {{0xFFDDF6EE, 0xFF8BE0C8, 0xFF9CC7FF, 0xFFD9B8FF}, {0xFF04101E, 0xFF0E8F78, 0xFF2456C8, 0xFF6E2BB0}},
            {{0xFFFFE7D1, 0xFFFFB27A, 0xFFFF8FA3, 0xFFFFD66E}, {0xFF170A1C, 0xFFC2482F, 0xFF99255F, 0xFFB9761F}},
            {{0xFFD9F4FF, 0xFF6FCBF2, 0xFF7FE3D4, 0xFFA9B8FF}, {0xFF031420, 0xFF0B6C9C, 0xFF0D8579, 0xFF2C3BA0}},
            {{0xFFF6E3FF, 0xFFD59BFF, 0xFFFF9CCB, 0xFF9DB1FF}, {0xFF12061F, 0xFF6B1FA3, 0xFFA81F69, 0xFF2D36A6}}};

    private Wallpapers() {
    }

    /** The saved choice; without one, the owner's copied-in picture if there is any, else the first painting. */
    static String choice(Context c) {
        boolean own = new File(c.getExternalFilesDir(null), "wallpaper-light.jpg").exists();
        String saved = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE).getString("wallpaper", own ? "own" : IDS[0]);
        return saved.equals("own") && !own ? IDS[0] : saved;
    }

    /** Draws a wallpaper over the whole canvas; a missing or damaged picture becomes the first painting. */
    static void draw(Context context, Canvas c, String choice, boolean dark) {
        Bitmap own = choice.equals("own") ? picture(context, dark ? "wallpaper-dark.jpg" : "wallpaper-light.jpg")
                : choice.equals("picked") ? picture(context, "wallpaper-picked.jpg") : null;
        if (own == null) {
            paint(c, choice, dark);
            return;
        }
        float k = Math.max(c.getWidth() / (float) own.getWidth(), c.getHeight() / (float) own.getHeight());
        float x = c.getWidth() / 2f, y = c.getHeight() / 2f, w = own.getWidth() * k / 2, h = own.getHeight() * k / 2;
        c.drawBitmap(own, null, new RectF(x - w, y - h, x + w, y + h), new Paint(Paint.FILTER_BITMAP_FLAG));
        own.recycle();
    }

    /** Reads the owner's picture at about screen size, however large the file is; null when missing or broken. */
    private static Bitmap picture(Context c, String name) {
        String path = new File(c.getExternalFilesDir(null), name).getPath();
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0) return null;
        o.inSampleSize = Logic.sample(o.outWidth, o.outHeight, 1920, 1080);
        o.inJustDecodeBounds = false;
        try {
            return BitmapFactory.decodeFile(path, o);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    static void paint(Canvas c, String id, boolean dark) {
        int at = Math.max(0, java.util.Arrays.asList(IDS).indexOf(id));
        int[] k = COLOURS[at][dark ? 1 : 0];
        int w = c.getWidth(), h = c.getHeight();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        if (at >= 6) {
            c.drawColor(k[0]);
            float[][] spots = {{0.15f, 0.25f, 0.75f}, {0.85f, 0.2f, 0.65f}, {0.6f, 0.95f, 0.8f}, {0.1f, 1f, 0.5f}};
            for (int i = 0; i < spots.length; i++) {
                int colour = k[1 + i % 3];
                float x = spots[i][0] * w, y = spots[i][1] * h, r = spots[i][2] * w * 0.75f;
                p.setShader(new RadialGradient(x, y, r, new int[]{colour, colour & 0xFFFFFF | 0x99000000,
                        colour & 0xFFFFFF}, new float[]{0, 0.4f, 1}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
            }
            return;
        }
        p.setShader(new LinearGradient(0, 0, 0, h * 0.72f, k[0], k[1], Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        for (int i = 0; i < 5; i++) {
            float base = 520 + i * 105, amp = 95 - i * 9;
            Path path = new Path();
            path.moveTo(0, h);
            for (int x = 0; x <= w; x += 8) {
                double t = x / (double) w;
                path.lineTo(x, (float) (base + amp * Math.sin(t * (3.1 + i * 0.7) + i * 1.9 + at * 1.3)
                        + amp * 0.35 * Math.sin(t * (7.3 + i) + i * 0.8 + at)));
            }
            path.lineTo(w, h);
            path.close();
            p.setShader(new LinearGradient(0, base - amp, w * 0.25f, base + 330, Logic.mix(k[2], k[3], i / 5f),
                    Logic.mix(k[2], k[3], (i + 1.4f) / 5.4f), Shader.TileMode.CLAMP));
            c.drawPath(path, p);
        }
    }
}
