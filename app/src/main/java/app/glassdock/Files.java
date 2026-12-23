package app.glassdock;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Backup files, in GlassDock's own folder, where Restore finds them. A copy goes to Download/GlassDock, which stays
 * when GlassDock is removed.
 */
final class Files {
    /** The automatic backup made before a restore; only the last one is kept. */
    static final String BEFORE = "Before the last restore";
    private static final int MOST = 100_000;

    private Files() {
    }

    private static File folder(Context c) {
        File f = new File(c.getExternalFilesDir(null), "backups");
        f.mkdirs();
        return f;
    }

    private static File file(Context c, String name) {
        return new File(folder(c), name + ".txt");
    }

    /** Newest first; the automatic one last. */
    static List<String> list(Context c) {
        List<String> out = new ArrayList<>();
        String[] names = folder(c).list();
        if (names != null) for (String n : names) if (n.endsWith(".txt")) out.add(n.substring(0, n.length() - 4));
        out.sort(Collections.reverseOrder());
        if (out.remove(BEFORE)) out.add(BEFORE);
        return out;
    }

    /** Saves under a name, or under the present time; gives the name back, or null when it failed. */
    static String save(Context c, String text, String name) {
        boolean own = name.isEmpty();
        if (own) name = new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(new Date());
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        File to = file(c, name), part = new File(to + ".part");
        try (OutputStream out = new FileOutputStream(part)) {
            out.write(data);
        } catch (IOException full) {
            part.delete();
            return null;
        }
        if (!part.renameTo(to)) return null;
        if (own && Build.VERSION.SDK_INT >= 29) copy(c, name, data);
        return name;
    }

    private static void copy(Context c, String name, byte[] data) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "GlassDock " + name + ".txt");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/GlassDock");
        try {
            Uri to = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (to == null) return;
            try (OutputStream out = c.getContentResolver().openOutputStream(to)) {
                if (out != null) out.write(data);
            }
        } catch (IOException | RuntimeException noCopy) {
            // The backup itself is saved.
        }
    }

    static String read(Context c, String name) {
        try (InputStream in = new FileInputStream(file(c, name))) {
            return read(in);
        } catch (IOException gone) {
            return null;
        }
    }

    static String read(Context c, Uri from) {
        try (InputStream in = c.getContentResolver().openInputStream(from)) {
            return in == null ? null : read(in);
        } catch (IOException | RuntimeException refused) {
            return null;
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] part = new byte[4096];
        for (int n; (n = in.read(part)) > 0; ) {
            out.write(part, 0, n);
            if (out.size() > MOST) throw new IOException("no backup");
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static void remove(Context c, String name) {
        file(c, name).delete();
    }
}
