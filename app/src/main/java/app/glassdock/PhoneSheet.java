package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.view.Gravity;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Send from phone: a QR code on the left, what has arrived on the right. The phone can only reach the TV while this is open. */
final class PhoneSheet extends Sheet {
    interface Host {
        /** Something new is in Pictures or Movies. */
        void arrived();

        void wallpaper(File picture);

        void search(String text);

        void note(String text);

        void finder();

        /** The window was closed with Back or Done. */
        void back();
    }

    private static final float W = 1480, H = 820, LEFT = 70, CODE = 520, TOP = 134, RIGHT = LEFT + CODE + 80;
    private final Host host;
    private Phone phone;
    private boolean[][] code;
    private String text = "", busy = "", wrong = "";
    private boolean copied;
    private int at, files;
    private final List<Object[]> got = new ArrayList<>();   // name, small picture or null, kind; newest first

    PhoneSheet(Context c, boolean dark, Supplier<Bitmap> behind, Host host) {
        super(c, dark, behind, W, H, Gravity.CENTER, 0, 0);
        this.host = host;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onStart() {
        super.onStart();
        Context c = getContext().getApplicationContext();
        InetAddress here = Inbox.here(c);
        if (here == null) wrong = "Connect the TV to your home network first.";
        else try {
            String page = page(c);
            phone = new Phone(here, new Phone.Host() {
                @Override
                public String page() {
                    return page;
                }

                @Override
                public boolean file(String name, int kind, boolean wallpaper, byte[] first, InputStream rest, long length) throws IOException {
                    return take(c, name, kind, wallpaper, first, rest, length);
                }

                @Override
                public void text(String s) {
                    later(() -> {
                        text = s;
                        copied = false;
                        at = 0;
                        Sounds.pop();
                        refresh();
                    }, 0);
                }
            });
            code = Qr.of(phone.address);
        } catch (IOException noDoor) {
            wrong = "The TV did not allow it.";
        }
        refresh();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (phone != null) phone.close();
        phone = null;
        code = null;
        busy = "";
    }

    /** The page for the phone, in the language of the TV. */
    private static String page(Context c) throws IOException {
        try (InputStream in = c.getResources().openRawResource(R.raw.phone)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] part = new byte[8192];
            for (int n; (n = in.read(part)) > 0; ) out.write(part, 0, n);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{\\{(.+?)\\}\\}").matcher(out.toString("UTF-8"));
            StringBuffer all = new StringBuffer();
            while (m.find()) m.appendReplacement(all, java.util.regex.Matcher.quoteReplacement(Text.t(m.group(1)).replace("&", "&amp;")
                    .replace("<", "&lt;").replace("\"", "&quot;").replace("'", "&#39;")));
            return m.appendTail(all).toString();
        }
    }

    /** Runs on a thread of the server. */
    private boolean take(Context c, String name, int kind, boolean wallpaper, byte[] first, InputStream rest, long length) throws IOException {
        int[] shown = {-1};
        java.util.function.LongConsumer progress = done -> {
            int percent = (int) (100 * done / Math.max(1, length));
            if (percent == shown[0]) return;
            shown[0] = percent;
            later(() -> {
                busy = percent >= 100 ? "" : percent + "%";
                refresh();
            }, 0);
        };
        try {
            if (wallpaper) {
                File f = Inbox.wallpaper(c, first, rest, length, progress);
                if (f == null) return false;
                Bitmap small = Photos.read(c, f, 200, 200);
                later(() -> {
                    if (isShowing()) host.wallpaper(f);
                    add("Wallpaper", small, 0);
                }, 0);
                return true;
            }
            Uri uri = Inbox.keep(c, name, kind, first, rest, length, progress);
            if (uri == null) return false;
            Bitmap small = kind == Phone.PICTURE ? Photos.read(c, uri, 200, 200) : null;
            later(() -> {
                files++;
                host.arrived();
                add(name.isEmpty() ? kind == Phone.VIDEO ? "Video" : "Picture" : name, small, kind);
            }, 0);
            return true;
        } finally {
            later(() -> {
                busy = "";
                refresh();
            }, 0);
        }
    }

    private void add(String name, Bitmap small, int kind) {
        got.add(0, new Object[]{name, small, kind});
        while (got.size() > 4) got.remove(4);
        Sounds.pop();
        refresh();
    }

    private List<String> buttons() {
        List<String> out = new ArrayList<>();
        if (!text.isEmpty()) {
            out.add("Search");
            out.add("New note");
            out.add(copied ? "Copied" : "Copy");
        }
        if (files > 0) out.add("Open Finder");
        out.add("Done");
        return out;
    }

    @Override
    protected void move(int dx, int dy) {
        at = Logic.clamp(at + (dx != 0 ? dx : dy), 0, buttons().size() - 1);
    }

    @Override
    protected void ok() {
        String what = buttons().get(Math.min(at, buttons().size() - 1));
        if (what.equals("Copy") || what.equals("Copied")) {
            getContext().getSystemService(android.content.ClipboardManager.class)
                    .setPrimaryClip(android.content.ClipData.newPlainText("GlassDock", text));
            copied = true;
            return;
        }
        dismiss();
        switch (what) {
            case "Search": host.search(text); break;
            case "New note": host.note(text); break;
            case "Open Finder": host.finder(); break;
            default: host.back();
        }
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
        host.back();
    }

    @Override
    protected String describe() {
        List<String> all = buttons();
        at = Math.min(at, all.size() - 1);
        return (wrong.isEmpty() ? "" : Text.t(wrong) + " ") + (text.isEmpty() ? "" : text + ". ") + Text.t(all.get(at)) + ", " + Text.t(at + 1 + " of " + all.size());
    }

    @Override
    protected void draw(Canvas c) {
        label(c, "Send from phone", LEFT, 84, 40, bold, fg, Paint.Align.LEFT, 0);
        box(c, LEFT, TOP, LEFT + CODE, TOP + CODE, 40, 0xFFFFFFFF);
        if (code != null) {
            int n = code.length;
            float cell = (float) Math.floor((CODE - 56) / n), from = (CODE - cell * n) / 2;
            paint.setColor(0xFF000000);
            paint.setAntiAlias(false);   // no light lines between the squares
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (code[y][x]) {
                float px = LEFT + from + x * cell, py = TOP + from + y * cell;
                c.drawRect(px, py, px + cell, py + cell, paint);
            }
            paint.setAntiAlias(true);
            label(c, phone.address, LEFT + CODE / 2, TOP + CODE + 48, 21, regular, dim, Paint.Align.CENTER, CODE + 40);
        } else Glyphs.symbol(c, "Send from phone", LEFT + CODE / 2 - 90, TOP + CODE / 2 - 90, 180, 0xFF8E8E93);
        float y = TOP + 34, room = W - RIGHT - 60;
        if (!wrong.isEmpty()) label(c, wrong, RIGHT, y, 28, medium, fg, Paint.Align.LEFT, room);
        else {
            String[] steps = {"Connect the phone to the same Wi-Fi as this TV.", "Point its camera at the code and open the link.",
                    "Choose photos, a wallpaper or type a text."};
            for (int i = 0; i < 3; i++) {
                box(c, RIGHT, y - 28, RIGHT + 40, y + 12, 20, Look.accent);
                label(c, String.valueOf(i + 1), RIGHT + 20, y + 1, 24, bold, Look.ink, Paint.Align.CENTER, 0);
                label(c, steps[i], RIGHT + 60, y + 1, 27, regular, fg, Paint.Align.LEFT, room - 60);
                y += 58;
            }
        }
        y = TOP + 232;
        label(c, busy.isEmpty() ? "Received" : "Receiving\u2026", RIGHT, y, 25, bold, dim, Paint.Align.LEFT, 0);
        if (!busy.isEmpty()) label(c, busy, W - 60, y, 25, medium, dim, Paint.Align.RIGHT, 0);
        y += 22;
        if (!text.isEmpty()) {
            box(c, RIGHT, y, W - 60, y + 84, 22, tile);
            Glyphs.draw(c, "Note", RIGHT + 16, y + 16, 52, 0xFFFFFFFF);
            label(c, text.replaceAll("\\s+", " "), RIGHT + 86, y + 51, 26, medium, fg, Paint.Align.LEFT, room - 110);
            y += 98;
        }
        if (got.isEmpty() && text.isEmpty()) {
            box(c, RIGHT, y, W - 60, y + 84, 22, tile);
            label(c, "Nothing yet", RIGHT + room / 2, y + 51, 25, regular, dim, Paint.Align.CENTER, 0);
        }
        float w = (room - 3 * 16) / 4;
        for (int i = 0; i < got.size() && y < H - 230; i++) {
            Object[] one = got.get(i);
            float x = RIGHT + i * (w + 16);
            box(c, x, y, x + w, y + 132, 22, tile);
            Bitmap b = (Bitmap) one[1];
            if (b == null) Glyphs.draw(c, "Videos", x + w / 2 - 38, y + 14, 76, 0xFFFFFFFF);
            else {
                float k = Math.min((w - 24) / b.getWidth(), 84f / b.getHeight()), bw = b.getWidth() * k / 2, bh = b.getHeight() * k / 2;
                rect.set(x + w / 2 - bw, y + 54 - bh, x + w / 2 + bw, y + 54 + bh);
                paint.setColor(0xFF000000);
                c.drawBitmap(b, null, rect, paint);
            }
            label(c, (String) one[0], x + w / 2, y + 120, 19, regular, fg, Paint.Align.CENTER, w - 20);
        }
        List<String> all = buttons();
        float bw = 172, x = W - 60 - all.size() * (bw + 12) + 12, free = x - LEFT - 24;
        for (int i = 0; i < all.size(); i++, x += bw + 12) {
            box(c, x, H - 104, x + bw, H - 44, 30, i == at ? Look.accent : tile);
            label(c, all.get(i), x + bw / 2, H - 65, 25, medium, i == at ? Look.ink : fg, Paint.Align.CENTER, bw - 24);
        }
        if (free > 420) label(c, "Closing this window ends the connection.", LEFT, H - 66, 22, regular, dim, Paint.Align.LEFT, free);
    }
}
