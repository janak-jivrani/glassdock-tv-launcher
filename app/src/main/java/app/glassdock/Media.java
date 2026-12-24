package app.glassdock;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.MediaStore;
import android.util.Size;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pictures and videos on the TV and its drives, as Android's own index lists them. This only reads them. */
final class Media {
    private static final int MOST = 2000;

    static final class Item {
        Uri uri;
        String name = "", folder = "", volume = "";
        long bytes, date;   // date in seconds
        int seconds;
        boolean video;
    }

    private Media() {
    }

    /**
     * Android 13 and newer: Google Play keeps the permissions for all pictures and videos to gallery apps. Without them Android
     * lists only what this app saved itself, which is what came from the phone. Older versions show everything, once allowed.
     */
    static boolean onlyOwn(int sdk) {
        return sdk >= 33;
    }

    static boolean allowed(Context c) {
        return onlyOwn(Build.VERSION.SDK_INT)
                || c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** What the pictures in Android's index are called. */
    static String source() {
        return onlyOwn(Build.VERSION.SDK_INT) ? "Pictures from your phone" : "Pictures on this TV";
    }

    /** Newest first. */
    static List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        read(c, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, out);
        read(c, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, out);
        out.sort((a, b) -> Long.compare(b.date, a.date));
        return out;
    }

    private static void read(Context c, Uri table, boolean video, List<Item> out) {
        boolean volumes = Build.VERSION.SDK_INT >= 29;
        List<String> columns = new ArrayList<>(java.util.Arrays.asList(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                "bucket_display_name", MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED));
        if (volumes) columns.add(MediaStore.MediaColumns.VOLUME_NAME);
        if (video) columns.add("duration");
        try (Cursor q = c.getContentResolver().query(table, columns.toArray(new String[0]), null, null,
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            for (int n = 0; q != null && q.moveToNext() && n < MOST; n++) {
                Item i = new Item();
                i.video = video;
                i.uri = ContentUris.withAppendedId(table, q.getLong(0));
                if (q.getString(1) != null) i.name = q.getString(1);
                if (q.getString(2) != null) i.folder = q.getString(2);
                i.bytes = q.getLong(3);
                i.date = q.getLong(4);
                if (volumes && q.getString(5) != null) i.volume = q.getString(5);
                if (video) i.seconds = (int) (q.getLong(volumes ? 6 : 5) / 1000);
                out.add(i);
            }
        } catch (RuntimeException notReady) {
            // No permission, or the TV is still looking through its drives.
        }
    }

    /** The name of a drive as the TV shows it. */
    static String drive(Context c, String volume) {
        if (volume.isEmpty() || volume.equals("external_primary")) return "This TV";
        if (Build.VERSION.SDK_INT >= 30) {
            for (StorageVolume v : c.getSystemService(StorageManager.class).getStorageVolumes()) {
                if (volume.equals(v.getMediaStoreVolumeName())) return v.getDescription(c);
            }
        }
        return "USB drive";
    }

    static Bitmap thumb(Context c, Item i) {
        try {
            if (Build.VERSION.SDK_INT >= 29) return c.getContentResolver().loadThumbnail(i.uri, new Size(320, 320), null);
        } catch (IOException | RuntimeException | OutOfMemoryError broken) {
            return null;
        }
        return i.video ? null : Photos.read(c, i.uri, 320, 180);
    }

    static String size(long bytes) {
        if (bytes < 1000) return bytes + " B";
        String[] units = {"kB", "MB", "GB", "TB"};
        double v = bytes;
        int u = -1;
        while (v >= 999.5 && u < units.length - 1) {
            v /= 1000;
            u++;
        }
        return String.format(Locale.ROOT, v < 10 && u > 0 ? "%.1f %s" : "%.0f %s", v, units[u]);
    }

    static String length(int seconds) {
        return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    // ---- films for the screen saver -------------------------------------------------------------------------

    static File folder(Context c) {
        return new File(c.getExternalFilesDir(null), "videos");
    }

    /** The film chosen in Finder; without one, all in the owner's folder. */
    static List<Uri> films(Context c) {
        List<Uri> out = new ArrayList<>();
        String one = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE).getString("saver_video", "");
        if (!one.isEmpty()) {
            out.add(Uri.parse(one));
            return out;
        }
        folder(c).mkdirs();   // made by the app itself, else Android lets only ADB read what is copied in
        File[] files = folder(c).listFiles();
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File f : files) if (f.getName().toLowerCase(Locale.ROOT).matches(".*\\.(mp4|mkv|webm|mov|m4v)")) out.add(Uri.fromFile(f));
        }
        return out;
    }
}
