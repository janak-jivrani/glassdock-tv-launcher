package app.glassdock;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.LongConsumer;

/** Where files from the phone go: Pictures/GlassDock and Movies/GlassDock, which Finder and other apps see too. */
final class Inbox {
    static final String FOLDER = "GlassDock";
    private static final long SPARE = 400_000_000;   // a TV without any room left stops working well

    private Inbox() {
    }

    /** Android 9 and older ask before an app may write there. */
    static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT >= 29
                || c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** The address of the TV on the home network, or null without one. */
    static InetAddress here(Context c) {
        ConnectivityManager m = c.getSystemService(ConnectivityManager.class);
        LinkProperties p = m.getLinkProperties(m.getActiveNetwork());
        if (p != null) for (LinkAddress a : p.getLinkAddresses()) {
            InetAddress at = a.getAddress();
            if (at instanceof Inet4Address && at.isSiteLocalAddress()) return at;
        }
        return null;
    }

    private static void copy(byte[] first, InputStream in, OutputStream out, LongConsumer progress) throws IOException {
        out.write(first);
        byte[] part = new byte[65_536];
        long done = first.length;
        for (int n; (n = in.read(part)) > 0; ) {
            out.write(part, 0, n);
            progress.accept(done += n);
        }
        out.flush();
    }

    private static boolean room(long length) {
        return Environment.getDataDirectory().getUsableSpace() > length + SPARE;
    }

    private static boolean picture(InputStream in) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeStream(in, null, o);
        return o.outWidth > 0 && o.outHeight > 0;
    }

    /** Writes one picture for the wallpaper to a file of our own; null when it is none. */
    static File wallpaper(Context c, byte[] first, InputStream in, long length, LongConsumer progress) throws IOException {
        if (!room(length)) return null;
        File to = File.createTempFile("phone", ".img", c.getCacheDir());
        try (OutputStream out = new FileOutputStream(to)) {
            copy(first, in, out, progress);
        } catch (IOException cut) {
            to.delete();
            throw cut;
        }
        try (InputStream again = new FileInputStream(to)) {
            if (picture(again)) return to;
        }
        to.delete();
        return null;
    }

    /** Keeps a picture or video where every app finds it. Null when it is damaged or there is no room. */
    static Uri keep(Context c, String name, int kind, byte[] first, InputStream in, long length, LongConsumer progress) throws IOException {
        if (!room(length)) return null;
        String mime = Phone.mime(first), folder = kind == Phone.VIDEO ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES;
        if (name.isEmpty() || name.equalsIgnoreCase("image")) name = new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(new Date());
        name += Phone.ending(mime);
        if (Build.VERSION.SDK_INT < 29) return old(c, folder, name, kind, first, in, progress);
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder + "/" + FOLDER);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri to = r.insert(kind == Phone.VIDEO ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (to == null) return null;
        boolean whole = false;
        try {
            try (OutputStream out = r.openOutputStream(to)) {
                copy(first, in, out, progress);
            }
            if (kind == Phone.PICTURE) try (InputStream again = r.openInputStream(to)) {
                whole = picture(again);
            } else whole = true;
            if (!whole) return null;
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(to, v, null, null);
            return to;
        } finally {
            if (!whole) r.delete(to, null, null);   // nobody has seen it yet
        }
    }

    private static Uri old(Context c, String folder, String name, int kind, byte[] first, InputStream in, LongConsumer progress) throws IOException {
        File dir = new File(Environment.getExternalStoragePublicDirectory(folder), FOLDER);
        dir.mkdirs();
        File to = new File(dir, name);
        for (int i = 2; to.exists(); i++) to = new File(dir, name.replaceFirst("(\\.[a-z0-9-]+)$", " " + i + "$1"));
        boolean whole = false;
        try {
            try (OutputStream out = new FileOutputStream(to)) {
                copy(first, in, out, progress);
            }
            if (kind == Phone.PICTURE) try (InputStream again = new FileInputStream(to)) {
                whole = picture(again);
            } else whole = true;
        } finally {
            if (!whole) to.delete();
        }
        if (!whole) return null;
        MediaScannerConnection.scanFile(c, new String[]{to.getPath()}, null, null);
        return Uri.fromFile(to);
    }

    /** Removes a file that came from the phone. False when Android does not see it as ours any more. */
    static boolean remove(Context c, Uri item) {
        try {
            return c.getContentResolver().delete(item, null, null) > 0;
        } catch (RuntimeException notOurs) {
            return false;
        }
    }
}
