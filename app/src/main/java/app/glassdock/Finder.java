package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.text.format.DateFormat;
import android.view.Gravity;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Pictures and videos on the TV and its drives. OK opens a folder or a preview; holding OK offers more. */
final class Finder extends Sheet {
    private static final float W = 1480, H = 916, SIDE = 340, HEAD = 104, CELL_H = 236;
    private static final int COLS = 5, ROWS = 3, KEEP = 60;
    private final BiConsumer<List<Media.Item>, Integer> look;
    private final Consumer<Media.Item> more;
    private final Runnable send;
    private final List<String> side = new ArrayList<>(java.util.Arrays.asList("Recents", "Pictures", "Videos"));
    private final List<String> drives = new ArrayList<>();   // the volumes behind the entries after the first three
    private List<Media.Item> all;
    private List<Object> shown = new ArrayList<>();          // names of folders, then items
    private String folder;                                  // the open one, or null
    private int place, at = -1;                             // at -1: the remote is in the sidebar
    private final Map<Media.Item, Bitmap> thumbs = new LinkedHashMap<Media.Item, Bitmap>(80, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Media.Item, Bitmap> e) {
            return size() > KEEP;
        }
    };
    private final Set<Media.Item> asked = new HashSet<>();
    private final Path clip = new Path();
    private ExecutorService worker;

    Finder(Context c, boolean dark, Supplier<Bitmap> behind, BiConsumer<List<Media.Item>, Integer> look, Consumer<Media.Item> more, Runnable send) {
        super(c, dark, behind, W, H, Gravity.CENTER, 0, 0);
        this.look = look;
        this.more = more;
        this.send = send;
    }

    /** The drives may have changed while it was closed, so everything is listed anew. */
    @Override
    protected void onStart() {
        super.onStart();
        worker = Executors.newSingleThreadExecutor();
        Context c = getContext().getApplicationContext();
        worker.execute(() -> {
            List<Media.Item> found = Media.list(c);
            Map<String, String> names = new LinkedHashMap<>();
            for (Media.Item i : found) if (!names.containsKey(i.volume)) names.put(i.volume, Media.drive(c, i.volume));
            later(() -> {
                boolean phone = sending();
                all = found;
                while (side.size() > 3) side.remove(3);
                drives.clear();
                for (Map.Entry<String, String> e : names.entrySet()) {
                    drives.add(e.getKey());
                    side.add(e.getValue());
                }
                place = phone ? side.size() : Math.min(place, side.size() - 1);
                list();
            }, 0);
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        worker.shutdownNow();
        thumbs.clear();
        asked.clear();
    }

    /** The last entry of the sidebar is no folder but leads to the window for the phone. */
    private boolean sending() {
        return place == side.size();
    }

    /** Goes to the one that was seen last in the preview. */
    void at(Media.Item item) {
        int i = shown.indexOf(item);
        if (i < 0) return;
        at = i;
        refresh();
    }

    private void list() {
        shown = new ArrayList<>();
        Map<String, Integer> folders = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<Media.Item> files = new ArrayList<>();
        if (all != null && !sending()) for (Media.Item i : all) {
            boolean here = place == 0 || place == 1 && !i.video || place == 2 && i.video || place > 2 && i.volume.equals(drives.get(place - 3));
            if (!here) continue;
            if (place > 2 && folder == null) folders.merge(i.folder, 1, Integer::sum);
            else if (place <= 2 || i.folder.equalsIgnoreCase(folder)) files.add(i);
            if (place == 0 && files.size() >= 100) break;
        }
        shown.addAll(folders.keySet());
        shown.addAll(files);
        if (at >= 0) at = shown.isEmpty() ? -1 : Math.min(at, shown.size() - 1);
        refresh();
    }

    @Override
    protected void move(int dx, int dy) {
        if (at < 0) {
            if (dx > 0 && !shown.isEmpty()) at = 0;
            else if (dy != 0) {
                int to = Logic.clamp(place + dy, 0, side.size());
                if (to == place) return;
                place = to;
                folder = null;
                list();
            }
        } else if (dx < 0 && at % COLS == 0) at = -1;
        else if (dx > 0 && at % COLS == COLS - 1) return;
        else at = Math.max(dy < 0 && at < COLS ? at : 0, Logic.grid(at, dx, dy, COLS, shown.size()));
    }

    @Override
    protected void ok() {
        if (at < 0) {
            if (!shown.isEmpty()) at = 0;
            else if (all != null) {
                dismiss();
                send.run();
            }
        } else if (shown.get(at) instanceof String) {
            folder = (String) shown.get(at);
            at = 0;
            list();
        } else {
            List<Media.Item> files = new ArrayList<>();
            for (Object o : shown) if (o instanceof Media.Item) files.add((Media.Item) o);
            look.accept(files, files.indexOf(shown.get(at)));
        }
    }

    @Override
    protected boolean play() {
        if (at >= 0 && shown.get(at) instanceof Media.Item) ok();
        return true;
    }

    @Override
    protected boolean hold() {
        if (at >= 0 && shown.get(at) instanceof Media.Item) {
            Media.Item i = (Media.Item) shown.get(at);
            dismiss();
            more.accept(i);
        }
        return true;
    }

    @Override
    public void onBackPressed() {
        if (folder != null) {
            String from = folder;
            folder = null;
            list();
            at = Math.max(0, shown.indexOf(from));
        } else if (at >= 0) at = -1;
        else {
            super.onBackPressed();
            return;
        }
        refresh();
    }

    @Override
    protected String describe() {
        if (at < 0) return Text.t(sending() ? "Send from phone" : side.get(place)) + ", " + Text.t(place + 1 + " of " + (side.size() + 1));
        Object o = shown.get(at);
        return (o instanceof String ? (String) o : ((Media.Item) o).name) + ", " + Text.t(at + 1 + " of " + shown.size());
    }

    @Override
    protected void draw(Canvas c) {
        box(c, SIDE, 2, W - 2, H - 2, 38, dark ? 0xF51F2023 : 0xFAFFFFFF);
        box(c, SIDE, 2, SIDE + 60, H - 2, 0, dark ? 0xFF1F2023 : 0xFFFFFFFF);
        int[] lights = {0xFFFF5F57, 0xFFFEBC2E, 0xFF28C840};
        for (int i = 0; i < 3; i++) box(c, 38 + i * 46, 38, 66 + i * 46, 66, 14, lights[i]);
        float y = 112;
        for (int i = 0; i <= side.size(); i++) {
            boolean phone = i == side.size();
            if (phone && i > 3) y += 18;
            if (i == 0 || i == 3 && !phone) {
                label(c, i == 0 ? "Favourites" : "Locations", 34, y + 24, 20, bold, dim, Paint.Align.LEFT, 0);
                y += 40;
            }
            boolean on = i == place, lit = on && at < 0;
            if (on) box(c, 18, y, SIDE - 18, y + 58, 18, lit ? Look.accent : dark ? 0x24FFFFFF : 0x1F000000);
            Glyphs.symbol(c, phone ? "Send from phone" : i == 0 ? "Recents" : i == 1 ? "Pictures" : i == 2 ? "Videos" : "Storage and reset", 34, y + 13, 32, lit ? Look.ink : Look.accent);
            label(c, phone ? "Send from phone" : side.get(i), 80, y + 38, 26, on ? medium : regular, lit ? Look.ink : fg, Paint.Align.LEFT, SIDE - 110);
            y += 62;
            if (i == 2) y += 18;
        }
        float left = SIDE + 24, cell = (W - left - 24) / COLS;
        label(c, folder != null ? folder : sending() ? "Send from phone" : side.get(place), left + 14, 66, 31, bold, fg, Paint.Align.LEFT, 640);
        if (!shown.isEmpty()) label(c, shown.size() == 1 ? "1 item" : shown.size() + " items", W - 40, 64, 24, regular, dim, Paint.Align.RIGHT, 300);
        if (shown.isEmpty()) {
            float mid = (SIDE + W) / 2;
            Glyphs.symbol(c, sending() ? "Send from phone" : "Folder", mid - 60, 330, 120, dim);
            label(c, all == null ? "Looking\u2026" : sending() ? "Press OK to begin" : "Nothing here yet", mid, 510, 32, medium, fg, Paint.Align.CENTER, 0);
            if (all != null) label(c, sending() ? "Scan a code with your phone and send photos, videos or text to this TV." : "Press OK to send some from your phone, or plug in a USB drive.", mid, 556, 24, regular, dim, Paint.Align.CENTER, W - SIDE - 80);
            return;
        }
        int rows = (shown.size() + COLS - 1) / COLS, first = Logic.clamp(Math.max(0, at) / COLS - 1, 0, Math.max(0, rows - ROWS));
        for (int i = first * COLS; i < Math.min(shown.size(), (first + ROWS) * COLS); i++) {
            float x = left + i % COLS * cell, top = HEAD + (i / COLS - first) * CELL_H, mid = x + cell / 2;
            boolean on = i == at;
            Object o = shown.get(i);
            if (on) box(c, x + 6, top, x + cell - 6, top + 172, 18, dark ? 0x2EFFFFFF : 0x17000000);
            String name;
            if (o instanceof String) {
                name = (String) o;
                Glyphs.draw(c, "Folder", mid - 58, top + 26, 116, 0xFFFFFFFF);
            } else {
                Media.Item item = (Media.Item) o;
                name = item.name;
                file(c, item, mid, top + 86);
            }
            if (on) box(c, x + 12, top + 178, x + cell - 12, top + 216, 10, Look.accent);
            label(c, name.isEmpty() ? "Without a name" : name, mid, top + 205, 21, on ? medium : regular, on ? Look.ink : fg, Paint.Align.CENTER, cell - 34);
        }
        if (at >= 0 && shown.get(at) instanceof Media.Item) {
            Media.Item i = (Media.Item) shown.get(at);
            String s = DateFormat.getMediumDateFormat(getContext()).format(new Date(i.date * 1000)) + "   " + Media.size(i.bytes);
            label(c, i.video ? s + "   " + Media.length(i.seconds) : s, left + 14, H - 30, 23, regular, dim, Paint.Align.LEFT, 0);
            label(c, "Hold OK for more", W - 40, H - 30, 23, regular, dim, Paint.Align.RIGHT, 0);
        }
    }

    private void file(Canvas c, Media.Item item, float x, float y) {
        Bitmap b = thumbs.get(item);
        if (b == null) {
            Glyphs.draw(c, item.video ? "Videos" : "Pictures", x - 48, y - 48, 96, 0xFFFFFFFF);
            if (asked.add(item) && !worker.isShutdown()) worker.execute(() -> {
                Bitmap small = Media.thumb(getContext().getApplicationContext(), item);
                if (small != null) later(() -> {
                    thumbs.put(item, small);
                    asked.remove(item);   // may be asked for again once it had to go
                    refresh();
                }, 0);
            });
            return;
        }
        float k = Math.min(190f / b.getWidth(), 142f / b.getHeight()), w = b.getWidth() * k / 2, h = b.getHeight() * k / 2;
        rect.set(x - w, y - h, x + w, y + h);
        clip.rewind();
        clip.addRoundRect(rect, 10, 10, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        paint.setColor(0xFF000000);
        c.drawBitmap(b, null, rect, paint);
        c.restore();
        if (item.video) {
            box(c, x - 26, y - 26, x + 26, y + 26, 26, 0x99000000);
            Glyphs.symbol(c, "Start now", x - 14, y - 16, 32, 0xFFFFFFFF);
        }
    }
}
