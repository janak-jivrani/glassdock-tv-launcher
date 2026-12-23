package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.AudioManager;
import android.provider.Settings;
import android.view.Gravity;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Quick switches in the corner of the screen: network, looks, timer, volume and what is playing. The owner chooses which
 * tiles there are and in what order, right here, behind the button at the bottom.
 */
final class ControlCenter extends Sheet {
    /** What the panel asks of the home screen. */
    interface Host {
        boolean isDark();

        void toggleDark();

        /** Switches Focus or Night Shift, by its name. */
        void toggle(String name);

        String network();

        /** Opens the page or window behind a tile, by the tile's name. */
        void openTile(String name);
    }

    private static final float W = 640, PAD = 24, GAP = 16, TILE = 112, BUTTON = 58, MOST = 980;
    private static final int[] TIMES = {0, 15, 30, 60, 90};
    private static final int USE = 0, EDIT = 1, ADD = 2;

    private final Host host;
    private final AudioManager audio;
    private final SharedPreferences prefs;
    private List<String> tiles;
    private List<List<String>> rows;
    private int mode, row, col, minutes;
    private int act = -1;       // while editing, 0 or 1 on a tile that offers Move and Remove
    private boolean lifted;     // a tile that the arrows move
    private float scroll;

    ControlCenter(Context c, Host host, Supplier<Bitmap> behind) {
        super(c, host.isDark(), behind, W, 400, Gravity.TOP | Gravity.RIGHT, 28, 64);
        this.host = host;
        audio = c.getSystemService(AudioManager.class);
        prefs = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
        tiles = Controls.parse(prefs.getString("controls", null));
        arrange();
    }

    ControlCenter edit() {
        mode = EDIT;
        arrange();
        return this;
    }

    /** What is playing has a tile only while something plays, or while the tiles are being arranged. */
    private void arrange() {
        List<String> list = new ArrayList<>(mode == ADD ? Controls.unused(tiles) : tiles);
        if (mode == USE && Notices.playing() == null) list.remove("Now Playing");
        rows = new ArrayList<>();
        if (mode != ADD) rows = Controls.rows(list);
        else for (int i = 0; i < list.size(); i += 2) rows.add(list.subList(i, Math.min(list.size(), i + 2)));
        row = Logic.clamp(row, 0, rows.size());
        col = Logic.clamp(col, 0, (row == rows.size() ? buttons().length : rows.get(row).size()) - 1);
        float tall = Math.min(MOST, 2 * PAD + rows.size() * (TILE + GAP) + BUTTON);
        if (height != tall) size(tall);
    }

    /** The buttons below the tiles. */
    private String[] buttons() {
        return mode == USE ? new String[]{"Edit controls"} : mode == ADD ? new String[]{"Done"} : new String[]{"Add a control", "Done"};
    }

    private void go(int mode) {
        this.mode = mode;
        row = col = 0;
        act = -1;
        arrange();
    }

    private void save() {
        prefs.edit().putString("controls", String.join(",", tiles)).apply();
        arrange();
    }

    private void find(String name) {
        for (int r = 0; r < rows.size(); r++) if (rows.get(r).contains(name)) {
            row = r;
            col = rows.get(r).indexOf(name);
        }
    }

    @Override
    protected void update() {
        arrange();
    }

    private String at() {
        return row == rows.size() ? buttons()[col] : rows.get(row).get(col);
    }

    private String state(String name) {
        switch (name) {
            case "Wi-Fi": return host.network();
            case "Bluetooth":
                return Settings.Global.getInt(getContext().getContentResolver(), "bluetooth_on", 0) != 0 ? "On" : "Off";
            case "Dark": return host.isDark() ? "On" : "Off";
            case "Focus": {
                Focus now = Focus.active(getContext());
                return now == null ? "Off" : now.name;
            }
            case "Night Shift": return Plan.SHIFT.on(getContext()) ? "On" : "Off";
            case "Sleep timer": {
                int left = HomeService.sleepLeft();
                return left == 0 ? "Off" : left + " min";
            }
            case "Notifications": {
                int n = Notices.count();
                return !Notices.allowed() ? "Off" : n == 0 ? "None" : n + " new";
            }
            case "Sound": return audio.isVolumeFixed() ? "Fixed by the TV" : level() + "%";
            case "Now Playing": return Notices.title();
            default: return "";
        }
    }

    private int level() {
        int max = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        return audio.isStreamMute(AudioManager.STREAM_MUSIC) ? 0
                : Math.round(100f * audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max);
    }

    @Override
    protected String describe() {
        if (act >= 0) return Text.t(act == 0 ? "Move" : "Remove");
        String state = mode == USE && row < rows.size() ? state(at()) : "";
        return Text.t(at().equals("Dark") ? "Dark mode" : at()) + (state.isEmpty() ? "" : ", " + Text.t(state));
    }

    @Override
    protected void move(int dx, int dy) {
        if (lifted) {
            String name = at();
            int from = tiles.indexOf(name), to = from + dx;
            if (dy != 0) {
                int r = row + dy;
                if (r < 0 || r >= rows.size()) return;
                to = tiles.indexOf(rows.get(r).get(Math.min(col, rows.get(r).size() - 1)));
            }
            if (to < 0 || to >= tiles.size()) return;
            tiles.remove(from);
            tiles.add(to, name);
            save();
            find(name);
        } else if (act >= 0) act = dx == 0 ? act : dx > 0 ? 1 : 0;
        else if (mode == USE && dx != 0 && at().equals("Sound")) volume(dx);
        else if (mode == USE && dx != 0 && at().equals("Now Playing")) Notices.skip(dx);
        else {
            row = Logic.clamp(row + dy, 0, rows.size());
            col = Logic.clamp(col + dx, 0, (row == rows.size() ? buttons().length : rows.get(row).size()) - 1);
        }
    }

    /** Leads to the page behind a tile that only switches. */
    @Override
    protected boolean hold() {
        if (mode != USE || row == rows.size()) return false;
        dismiss();
        host.openTile("page " + at());
        return true;
    }

    @Override
    public void onBackPressed() {
        if (lifted || act >= 0) {
            lifted = false;
            act = -1;
        } else if (mode == ADD) go(EDIT);
        else if (mode == EDIT) go(USE);
        else super.onBackPressed();
        refresh();
    }

    /** OK while the tiles are being arranged. */
    private void okEdit() {
        String name = at();
        if (lifted) lifted = false;
        else if (row == rows.size()) go(name.equals("Add a control") ? ADD : mode == ADD ? EDIT : USE);
        else if (mode == ADD) {
            tiles.add(name);
            save();
        } else if (act < 0) act = 0;
        else {
            lifted = act == 0;
            if (act == 1) {
                tiles.remove(name);
                save();
            }
            act = -1;
        }
    }

    /** About a twentieth of the range per press; many TVs count to 100. */
    private void volume(int by) {
        if (audio.isVolumeFixed()) return;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), step = Math.max(1, max / 20);
        try {
            if (by > 0 && audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
            }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Logic.clamp(
                    audio.getStreamVolume(AudioManager.STREAM_MUSIC) + by * step, 0, max), 0);
        } catch (SecurityException doNotDisturb) {
            // The TV refuses while "do not disturb" is on; the slider simply stays.
        }
    }

    @Override
    protected void ok() {
        if (mode != USE || row == rows.size()) {
            if (mode == USE) go(EDIT);
            else okEdit();
            return;
        }
        String name = at();
        switch (name) {
            case "Dark":
                host.toggleDark();
                setDark(host.isDark());
                later(this::refresh, 400);   // the matching wallpaper follows a moment later
                later(this::refresh, 1200);
                break;
            case "Focus": host.toggle(name); break;
            case "Night Shift":
                if (!HomeService.connected) dismiss();   // the home screen then says what is missing
                host.toggle(name);
                break;
            case "Sleep timer": {
                int i = HomeService.sleepLeft() == 0 ? 0 : Logic.clamp(minutes, 0, TIMES.length - 1);
                minutes = (i + 1) % TIMES.length;
                if (!HomeService.sleepAfter(TIMES[minutes])) {
                    dismiss();
                    host.openTile("No helper");
                }
                break;
            }
            case "Sound":
                if (!audio.isVolumeFixed()) {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
                }
                break;
            case "Now Playing": Notices.playPause(); break;
            default:
                dismiss();
                host.openTile(name);
        }
    }

    @Override
    protected void draw(Canvas c) {
        float full = 2 * PAD + rows.size() * (TILE + GAP) + BUTTON, most = Math.max(0, full - height);
        float y0 = PAD + row * (TILE + GAP);
        scroll = Math.max(0, Math.min(most, Math.max(y0 + TILE + PAD - height, Math.min(y0 - PAD, scroll))));
        c.save();
        c.clipRect(0, 8, W, height - 8);
        c.translate(0, -scroll);
        for (int r = 0; r < rows.size(); r++) {
            List<String> line = rows.get(r);
            int cols = mode == ADD ? 2 : line.size();
            float y = PAD + r * (TILE + GAP), w = (W - 2 * PAD - (cols - 1) * GAP) / cols;
            for (int i = 0; i < line.size(); i++) {
                float x = PAD + i * (w + GAP);
                boolean on = r == row && i == col;
                box(c, x, y, x + w, y + TILE, 30, on && lifted ? Look.accent : tile);
                if (on && act >= 0) {
                    acts(c, x, y, w);
                    continue;
                }
                if (on) ring(c, x, y, w, TILE);
                if (mode == USE) tile(c, line.get(i), x, y, w);
                else plain(c, line.get(i), x, y, w, on && lifted ? Look.ink : fg);
            }
        }
        String[] buttons = buttons();
        float y = PAD + rows.size() * (TILE + GAP), w = (W - 2 * PAD - (buttons.length - 1) * GAP) / buttons.length;
        for (int i = 0; i < buttons.length; i++) {
            float x = PAD + i * (w + GAP);
            boolean on = row == rows.size() && i == col;
            box(c, x, y, x + w, y + BUTTON, 29, on ? Look.accent : tile);
            label(c, buttons[i], x + w / 2, y + 38, 24, medium, on ? Look.ink : fg, Paint.Align.CENTER, w - 30);
        }
        c.restore();
    }

    private void ring(Canvas c, float x, float y, float w, float h) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(6);
        paint.setColor(Look.accent);
        c.drawRoundRect(x + 1, y + 1, x + w - 1, y + h - 1, 30, 30, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Move and Remove, side by side on the tile itself. */
    private void acts(Canvas c, float x, float y, float w) {
        for (int k = 0; k < 2; k++) {
            float from = x + 8 + k * (w - 12) / 2, to = from + (w - 20) / 2;
            box(c, from, y + 8, to, y + TILE - 8, 24, k == act ? Look.accent : tile);
            label(c, k == 0 ? "Move" : "Remove", (from + to) / 2, y + TILE / 2 + 9, 25, medium, k == act ? Look.ink : fg, Paint.Align.CENTER,
                    to - from - 12);
        }
    }

    /** A tile while the tiles are being arranged: only its sign and name, and what OK does with it. */
    private void plain(Canvas c, String name, float x, float y, float w, int ink) {
        Glyphs.symbol(c, name.equals("Dark") ? "Appearance" : name, x + 36, y + TILE / 2 - 20, 40, ink);
        label(c, name.equals("Dark") ? "Dark mode" : name, x + 100, y + 65, name.length() > 13 ? 23 : 25, medium, ink, Paint.Align.LEFT, w - 106);
        boolean add = mode == ADD;
        paint.setColor(add ? 0xFF34C759 : 0xFF8E8E93);
        c.drawCircle(x + 16, y + 16, 17, paint);
        paint.setColor(0xFFFFFFFF);
        c.drawRect(x + 8, y + 14.5f, x + 24, y + 17.5f, paint);
        if (add) c.drawRect(x + 14.5f, y + 8, x + 17.5f, y + 24, paint);
    }

    private void tile(Canvas c, String name, float x, float y, float w) {
        String state = state(name);
        if (name.equals("Sound")) slider(c, x, y, w, state);
        else if (name.equals("Now Playing")) playing(c, x, y, w);
        else {
            boolean on = name.equals("Dark") ? host.isDark()
                    : name.equals("Sleep timer") ? HomeService.sleepLeft() > 0
                    : name.equals("Focus") ? !state.equals("Off")
                    : name.equals("Bluetooth") || name.equals("Night Shift") ? state.equals("On")
                    : name.equals("Wi-Fi") ? !state.equals("Offline")
                    : name.equals("Notifications") && Notices.allowed();
            Focus now = name.equals("Focus") && on ? Focus.active(getContext()) : null;
            paint.setColor(on ? Look.accent : dark ? 0x33FFFFFF : 0x24000000);
            c.drawCircle(x + 56, y + TILE / 2, 33, paint);
            Glyphs.symbol(c, name.equals("Dark") ? "Appearance" : now != null ? now.icon() : name, x + 36, y + TILE / 2 - 20, 40, on ? Look.ink : fg);
            boolean two = !state.isEmpty();
            label(c, name.equals("Dark") ? "Dark mode" : name, x + 104, y + (two ? 52 : 65), name.length() > 13 ? 22 : 25, medium, fg, Paint.Align.LEFT, w - 116);
            if (two) label(c, state, x + 104, y + 82, 21, regular, dim, Paint.Align.LEFT, w - 116);
        }
    }

    private void slider(Canvas c, float x, float y, float w, String state) {
        label(c, "Sound", x + 26, y + 42, 25, medium, fg, Paint.Align.LEFT, 0);
        label(c, state, x + w - 26, y + 42, 21, regular, dim, Paint.Align.RIGHT, 0);
        float left = x + 26, right = x + w - 26, top = y + 58, full = right - left;
        box(c, left, top, right, top + 34, 17, dark ? 0x33FFFFFF : 0x24000000);
        float end = left + Math.max(34, full * (audio.isVolumeFixed() ? 1 : level() / 100f));
        box(c, left, top, end, top + 34, 17, dark ? 0xE6FFFFFF : 0xFFFFFFFF);
        Glyphs.symbol(c, "Sound", left + 6, top + 5, 24, 0xFF5A5A5E);
    }

    private void playing(Canvas c, float x, float y, float w) {
        Bitmap art = Notices.art();
        if (art != null) picture(c, art, x + 18, y + 18, 76, false);
        else Glyphs.draw(c, "Now Playing", x + 18, y + 18, 76, 0xFFFFFFFF);
        label(c, Notices.title(), x + 112, y + 50, 25, medium, fg, Paint.Align.LEFT, w - 300);
        label(c, Notices.artist(), x + 112, y + 82, 21, regular, dim, Paint.Align.LEFT, w - 300);
        Glyphs.symbol(c, "Previous", x + w - 170, y + 38, 36, fg);
        Glyphs.symbol(c, Notices.isPlaying() ? "Pause" : "Start now", x + w - 118, y + 34, 44, fg);
        Glyphs.symbol(c, "Next track", x + w - 58, y + 38, 36, fg);
    }
}
