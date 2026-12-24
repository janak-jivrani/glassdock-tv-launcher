package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.view.KeyEvent;

import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

/** Actions of a button that need no window, so they also work while another app is in front. */
final class Quick {
    static final List<String> ALL = Arrays.asList("Play or pause", "Next track", "Mute", "Focus on or off", "Light or dark");

    private Quick() {
    }

    static boolean is(String what) {
        return ALL.contains(what);
    }

    static void run(Context c, String what) {
        AudioManager audio = c.getSystemService(AudioManager.class);
        switch (what) {
            case "Play or pause": press(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); return;
            case "Next track": press(audio, KeyEvent.KEYCODE_MEDIA_NEXT); return;
            case "Mute":
                if (!audio.isVolumeFixed()) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                return;
            case "Focus on or off": Focus.toggle(c); return;
            case "Light or dark": {
                SharedPreferences p = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
                boolean dark = Logic.dark(p.getInt("appearance", 0), Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
                p.edit().putInt("appearance", dark ? 1 : 2).apply();
                return;
            }
            default:
        }
    }

    /** The same as the button of a remote: Android hands it to whatever played last. */
    private static void press(AudioManager audio, int code) {
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }
}
