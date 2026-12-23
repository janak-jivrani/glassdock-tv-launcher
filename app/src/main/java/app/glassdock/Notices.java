package app.glassdock;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Notifications and what is playing. It runs only after the owner allows it on the TV's own page. Nothing is stored
 * and nothing leaves the TV.
 */
public class Notices extends NotificationListenerService {
    private static volatile Notices self;
    /** Told on the main thread about every change, with the new notification or null. */
    static Consumer<StatusBarNotification> listener;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<MediaController> players = new ArrayList<>();
    private MediaController player;
    private Bitmap cover, small;
    private Bitmap art;
    private int tint;
    private static volatile int count;
    private static volatile java.util.Map<String, Integer> counts = java.util.Collections.emptyMap();
    private final MediaController.Callback song = new MediaController.Callback() {
        @Override
        public void onMetadataChanged(MediaMetadata m) {
            choose();
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState s) {
            choose();
        }

        @Override
        public void onSessionDestroyed() {
            choose();
        }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::follow;

    static boolean allowed() {
        return self != null;
    }

    /** Allowed by the owner, though Android may not have started it yet. */
    static boolean granted(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return list != null && list.contains(c.getPackageName() + "/");
    }

    @Override
    public void onListenerConnected() {
        self = this;
        recount();
        try {
            MediaSessionManager m = getSystemService(MediaSessionManager.class);
            ComponentName me = new ComponentName(this, Notices.class);
            m.addOnActiveSessionsChangedListener(sessions, me, main);
            follow(m.getActiveSessions(me));
        } catch (SecurityException notYet) {
            // Notifications work without it.
        }
        tell(null);
    }

    @Override
    public void onListenerDisconnected() {
        getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessions);
        self = null;
        follow(null);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification n) {
        recount();
        tell(shown(n) ? n : null);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification n) {
        recount();
        tell(null);
    }

    private static void recount() {
        List<StatusBarNotification> all = list();
        java.util.Map<String, Integer> by = new java.util.HashMap<>();
        for (StatusBarNotification n : all) by.merge(n.getPackageName(), 1, Integer::sum);
        count = all.size();
        counts = by;
    }

    private void tell(StatusBarNotification n) {
        main.post(() -> {
            if (listener != null) listener.accept(n);
        });
    }

    /** Listens to every player: one often exists long before it has anything to play. */
    private void follow(List<MediaController> list) {
        for (MediaController c : players) c.unregisterCallback(song);
        players.clear();
        if (list != null) players.addAll(list);
        for (MediaController c : players) c.registerCallback(song, main);
        choose();
    }

    /** Shows the player that plays, else one that is paused. */
    private void choose() {
        MediaController best = null;
        for (MediaController c : players) {
            PlaybackState s = c.getPlaybackState();
            if (s == null || c.getMetadata() == null) continue;
            boolean plays = s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING;
            if (plays) {
                best = c;
                break;
            }
            if (best == null && s.getState() == PlaybackState.STATE_PAUSED) best = c;
        }
        player = best;
        readArt();
        tell(null);
    }

    /** Covers can be several megabytes; a small copy is enough. */
    private void readArt() {
        art = null;
        if (player == null) cover = small = null;
        MediaMetadata m = player == null ? null : player.getMetadata();
        if (m == null) return;
        Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b == null) return;
        if (b != cover) small = Bitmap.createScaledBitmap(b, 200, 200, true);   // states change often, covers seldom
        if (b != cover) tint = average(small);
        cover = b;
        art = small;
    }

    /** The colour of a cover, dark enough for white letters on it. */
    private static int average(Bitmap b) {
        Bitmap soft = b.getConfig() == Bitmap.Config.HARDWARE ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
        if (soft == null) return 0;
        long r = 0, g = 0, l = 0;
        int n = 0;
        for (int y = 6; y < soft.getHeight(); y += 12) for (int x = 6; x < soft.getWidth(); x += 12, n++) {
            int p = soft.getPixel(x, y);
            r += p >> 16 & 255;
            g += p >> 8 & 255;
            l += p & 255;
        }
        if (n == 0) return 0;
        float k = Math.min(1, 115f / Math.max(1, Math.max(r, Math.max(g, l)) / (float) n));
        return 0xFF000000 | Math.round(r / (float) n * k) << 16 | Math.round(g / (float) n * k) << 8 | Math.round(l / (float) n * k);
    }

    /** The colour behind the widget, or 0 without a cover. */
    static int tint() {
        Notices s = self;
        return s == null || s.art == null ? 0 : s.tint;
    }

    /** Milliseconds; 0 when the player does not say. */
    static long length() {
        MediaController c = playing();
        MediaMetadata m = c == null ? null : c.getMetadata();
        return m == null ? 0 : Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
    }

    static long position() {
        MediaController c = playing();
        PlaybackState s = c == null ? null : c.getPlaybackState();
        if (s == null || s.getPosition() < 0) return 0;
        long since = s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0
                ? android.os.SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime() : 0;
        return Math.min(length(), s.getPosition() + (long) (since * s.getPlaybackSpeed()));
    }

    static MediaController playing() {
        Notices s = self;
        return s == null || s.player == null || s.player.getMetadata() == null ? null : s.player;
    }

    private static String text(String... keys) {
        MediaController c = playing();
        MediaMetadata m = c == null ? null : c.getMetadata();
        if (m != null) for (String key : keys) {
            CharSequence s = m.getText(key);
            if (s != null && s.length() > 0) return s.toString();
        }
        return "";
    }

    static String title() {
        return text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
    }

    static String artist() {
        return text(MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,
                MediaMetadata.METADATA_KEY_ALBUM);
    }

    static Bitmap art() {
        Notices s = self;
        return s == null ? null : s.art;
    }

    static boolean isPlaying() {
        MediaController c = playing();
        PlaybackState s = c == null ? null : c.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    static void playPause() {
        MediaController c = playing();
        if (c == null) return;
        if (isPlaying()) c.getTransportControls().pause();
        else c.getTransportControls().play();
    }

    static void skip(int by) {
        MediaController c = playing();
        if (c == null) return;
        if (by > 0) c.getTransportControls().skipToNext();
        else c.getTransportControls().skipToPrevious();
    }

    /** Leaves out what apps show only while they run, and the headers of groups. */
    private static boolean shown(StatusBarNotification n) {
        Notification x = n.getNotification();
        return n.isClearable() && (x.flags & Notification.FLAG_GROUP_SUMMARY) == 0 && !title(n).isEmpty();
    }

    static String title(StatusBarNotification n) {
        CharSequence s = n.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE);
        return s == null ? "" : s.toString();
    }

    static String body(StatusBarNotification n) {
        CharSequence s = n.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT);
        return s == null ? "" : s.toString().replace('\n', ' ');
    }

    /** Newest first. */
    static List<StatusBarNotification> list() {
        List<StatusBarNotification> out = new ArrayList<>();
        Notices s = self;
        try {
            if (s != null) for (StatusBarNotification n : s.getActiveNotifications()) if (shown(n)) out.add(n);
        } catch (RuntimeException disconnected) {
            // Android has just unbound the service.
        }
        out.sort((a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
        return out;
    }

    /** Counted when notifications come and go, so that drawing never has to ask Android. */
    static int count() {
        return self == null ? 0 : count;
    }

    /** How many notifications an app has, for the badge on its icon. */
    static int count(String pkg) {
        Integer n = self == null ? null : counts.get(pkg);
        return n == null ? 0 : n;
    }

    static void clear(StatusBarNotification n) {
        Notices s = self;
        if (s != null) s.cancelNotification(n.getKey());
    }

    static void open(Context c, StatusBarNotification n) {
        PendingIntent p = n.getNotification().contentIntent;
        if (p == null) return;
        Bundle how = null;
        if (Build.VERSION.SDK_INT >= 34) {
            how = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
        }
        try {
            p.send(c, 0, null, null, null, null, how);
            if ((n.getNotification().flags & Notification.FLAG_AUTO_CANCEL) != 0) clear(n);
        } catch (PendingIntent.CanceledException gone) {
            clear(n);
        }
    }
}
