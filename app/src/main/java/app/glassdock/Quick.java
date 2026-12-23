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
    static final List<String> ALL = Arrays.asList("Play or pause", "Next track", "Mute", "Night Shift on or off", "Focus on or off", "Light or dark");

    private Quick() {
    }

    static boolean is(String what) {
        return ALL.contains(what);
    }

    /** False when it needs the helper, which is off. */
    static boolean run(Context c, String what) {
        AudioManager audio = c.getSystemService(AudioManager.class);
        switch (what) {
            case "Play or pause": press(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); return true;
            case "Next track": press(audio, KeyEvent.KEYCODE_MEDIA_NEXT); return true;
            case "Mute":
                if (!audio.isVolumeFixed()) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                return true;
            case "Focus on or off": Focus.toggle(c); return true;
            case "Night Shift on or off":
                if (!HomeService.connected) return false;
                if (Plan.SHIFT.on(c)) Plan.SHIFT.stop(c);
                else Plan.SHIFT.start(c, 1);
                HomeService.shift();
                return true;
            case "Light or dark": {
                SharedPreferences p = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
                boolean dark = Logic.dark(p.getInt("appearance", 0), Calendar.getInstance().get(Calendar.HOUR_OF_DAY));
                p.edit().putInt("appearance", dark ? 1 : 2).apply();
                return true;
            }
            default: return true;
        }
    }

    /** The same as the button of a remote: Android hands it to whatever played last. */
    private static void press(AudioManager audio, int code) {
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }
}
