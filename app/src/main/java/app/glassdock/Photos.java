package app.glassdock;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/** The owner's pictures for the slideshow, as wallpaper and as screen saver. */
final class Photos {
    static final int TV = 0, FOLDER = 1;
    static final String[] EVERY = {"Every 5 minutes", "Every 15 minutes", "Every hour", "Every day"};
    private static final int[] MINUTES = {5, 15, 60, 1440};
    private static final int MOST = 1000;

    private Photos() {
    }

    static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    static boolean allowed(Context c) {
        return c.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
    }

    /** Until the owner chooses, a filled folder of wallpapers comes before the pictures on the TV. */
    static int source(Context c) {
        return prefs(c).getInt("slides_from", Wallpapers.files(c).isEmpty() ? TV : FOLDER);
    }

    /** Files or addresses of pictures; empty when there are none or the TV does not let us see them. */
    static List<Object> list(Context c) {
        return list(c, source(c));
    }

    static List<Object> list(Context c, int source) {
        List<Object> out = new ArrayList<>();
        if (source == FOLDER) {
            for (String name : Wallpapers.files(c)) out.add(new File(Wallpapers.folder(c), name));
            return out;
        }
        Uri table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor q = c.getContentResolver().query(table, new String[]{MediaStore.Images.Media._ID}, null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            while (q != null && q.moveToNext() && out.size() < MOST) out.add(ContentUris.withAppendedId(table, q.getLong(0)));
        } catch (RuntimeException notReady) {
            // No permission, or the TV is still looking through its drives.
        }
        return out;
    }

    /** Changes whenever the wallpaper is due for the next picture. */
    static long slot(Context c) {
        long now = System.currentTimeMillis();
        int every = Logic.clamp(prefs(c).getInt("slides_every", 1), 0, MINUTES.length - 1);
        return slot(now + TimeZone.getDefault().getOffset(now), MINUTES[every]);
    }

    static long slot(long local, int minutes) {
        return Math.floorDiv(local, minutes * 60_000L);
    }

    /** Which of n pictures is shown at a step: jumps about, yet shows every one before any comes back. */
    static int pick(long step, int n) {
        if (n < 2) return 0;
        int jump = Math.max(1, (int) Math.round(n * 0.618));
        while (gcd(jump, n) != 1) jump++;
        return (int) Math.floorMod(Math.floorMod(step, (long) n) * jump, (long) n);
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    /** The picture for a step; damaged ones are passed over. Null when none can be shown. */
    static Bitmap at(Context c, List<Object> list, long step) {
        for (int i = 0; i < Math.min(4, list.size()); i++) {
            Bitmap b = read(c, list.get(pick(step + i, list.size())), 1920, 1080);
            if (b != null) return b;
        }
        return null;
    }

    /** The next picture for the widget as a square, which it fills; null without any. */
    static Bitmap square(Context c, long step, int size) {
        List<Object> all = list(c, prefs(c).getInt("photos_from", TV));
        for (int i = 0; i < Math.min(4, all.size()); i++) {
            Bitmap b = read(c, all.get(pick(step + i, all.size())), size, size);
            if (b == null) continue;
            int side = Math.min(b.getWidth(), b.getHeight());
            try {
                Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                int left = (b.getWidth() - side) / 2, top = (b.getHeight() - side) / 3;   // faces are rather above the middle
                new android.graphics.Canvas(out).drawBitmap(b, new android.graphics.Rect(left, top, left + side, top + side),
                        new android.graphics.Rect(0, 0, size, size), new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
                b.recycle();
                return out;
            } catch (OutOfMemoryError e) {
                b.recycle();
                return null;
            }
        }
        return null;
    }

    /** Reads a picture at about the size needed, the right way up; null when missing or broken. */
    static Bitmap read(Context c, Object from, int width, int height) {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.Source s = from instanceof File ? ImageDecoder.createSource((File) from)
                        : ImageDecoder.createSource(c.getContentResolver(), (Uri) from);
                return ImageDecoder.decodeBitmap(s, (d, info, x) -> {
                    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    d.setTargetSampleSize(Logic.sample(info.getSize().getWidth(), info.getSize().getHeight(), width, height));
                });
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = open(c, from)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            if (o.outWidth <= 0) return null;
            o.inSampleSize = Logic.sample(o.outWidth, o.outHeight, width, height);
            o.inJustDecodeBounds = false;
            try (InputStream in = open(c, from)) {
                return BitmapFactory.decodeStream(in, null, o);
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private static InputStream open(Context c, Object from) throws IOException {
        return from instanceof File ? new java.io.FileInputStream((File) from)
                : c.getContentResolver().openInputStream((Uri) from);
    }
}
