package app.glassdock;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.media.AudioManager;
import android.provider.Settings;
import android.view.Gravity;

import java.util.function.Supplier;

/** Quick switches in the corner of the screen: network, looks, timer, volume and what is playing. */
final class ControlCenter extends Sheet {
    /** What the panel asks of the home screen. */
    interface Host {
        boolean isDark();

        void toggleDark();

        /** Switches Focus or Night Shift. */
        void toggle(Plan plan);

        String network();

        /** Opens the page or window behind a tile, by the tile's name. */
        void openTile(String name);
    }

    private static final float W = 640, PAD = 24, GAP = 16, TILE = 112;
    private static final int[] TIMES = {0, 15, 30, 60, 90};
    private static final String[][] ROWS = {{"Wi-Fi", "Bluetooth"}, {"Dark", "Night Shift"}, {"Sound"},
            {"Focus", "Sleep timer"}, {"Screen saver", "Notifications"}, {"Recent apps", "Settings"}, {"Now Playing"}};

    private final Host host;
    private final AudioManager audio;
    private int row, col, minutes;

    ControlCenter(Context c, Host host, Supplier<Bitmap> behind) {
        super(c, host.isDark(), behind, W, tall(), Gravity.TOP | Gravity.RIGHT, 28, 64);
        this.host = host;
        audio = c.getSystemService(AudioManager.class);
    }

    private static int rows() {
        return Notices.playing() != null ? ROWS.length : ROWS.length - 1;
    }

    private static float tall() {
        return 2 * PAD + rows() * TILE + (rows() - 1) * GAP;
    }

    @Override
    protected void update() {
        if (height != tall()) size(tall());
        row = Math.min(row, rows() - 1);
        col = Math.min(col, ROWS[row].length - 1);
    }

    private String at() {
        return ROWS[row][col];
    }

    private String state(String name) {
        switch (name) {
            case "Wi-Fi": return host.network();
            case "Bluetooth":
                return Settings.Global.getInt(getContext().getContentResolver(), "bluetooth_on", 0) != 0 ? "On" : "Off";
            case "Dark": return host.isDark() ? "On" : "Off";
            case "Focus": return Plan.FOCUS.on(getContext()) ? "On" : "Off";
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
        String state = state(at());
        return Text.t(at().equals("Dark") ? "Dark mode" : at()) + (state.isEmpty() ? "" : ", " + Text.t(state));
    }

    @Override
    protected void move(int dx, int dy) {
        if (dx != 0 && at().equals("Sound")) volume(dx);
        else if (dx != 0 && at().equals("Now Playing")) Notices.skip(dx);
        else {
            row = Logic.clamp(row + dy, 0, rows() - 1);
            col = Logic.clamp(col + dx, 0, ROWS[row].length - 1);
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
        String name = at();
        switch (name) {
            case "Dark":
                host.toggleDark();
                setDark(host.isDark());
                later(this::refresh, 400);   // the matching wallpaper follows a moment later
                later(this::refresh, 1200);
                break;
            case "Focus": host.toggle(Plan.FOCUS); break;
            case "Night Shift":
                if (!HomeService.connected) dismiss();   // the home screen then says what is missing
                host.toggle(Plan.SHIFT);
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
        for (int r = 0; r < rows(); r++) {
            float y = PAD + r * (TILE + GAP), w = (W - 2 * PAD - (ROWS[r].length - 1) * GAP) / ROWS[r].length;
            for (int i = 0; i < ROWS[r].length; i++) {
                float x = PAD + i * (w + GAP);
                String name = ROWS[r][i], state = state(name);
                box(c, x, y, x + w, y + TILE, 30, tile);
                if (r == row && i == col) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(6);
                    paint.setColor(Look.accent);
                    c.drawRoundRect(x + 1, y + 1, x + w - 1, y + TILE - 1, 30, 30, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                if (name.equals("Sound")) slider(c, x, y, w, state);
                else if (name.equals("Now Playing")) playing(c, x, y, w);
                else {
                    boolean on = name.equals("Dark") ? host.isDark()
                            : name.equals("Sleep timer") ? HomeService.sleepLeft() > 0
                            : name.equals("Bluetooth") || name.equals("Focus") || name.equals("Night Shift") ? state.equals("On")
                            : name.equals("Wi-Fi") ? !state.equals("Offline")
                            : name.equals("Notifications") && Notices.allowed();
                    paint.setColor(on ? Look.accent : dark ? 0x33FFFFFF : 0x24000000);
                    c.drawCircle(x + 56, y + TILE / 2, 33, paint);
                    Glyphs.symbol(c, name.equals("Dark") ? "Appearance" : name, x + 36, y + TILE / 2 - 20, 40, on ? Look.ink : fg);
                    boolean two = !state.isEmpty();
                    label(c, name.equals("Dark") ? "Dark mode" : name, x + 104, y + (two ? 52 : 65), 25, medium, fg,
                            Paint.Align.LEFT, w - 116);
                    if (two) label(c, state, x + 104, y + 82, 21, regular, dim, Paint.Align.LEFT, w - 116);
                }
            }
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
