package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.SoundPool;

/** Two soft sounds for moving and choosing. Off unless switched on in Settings. */
final class Sounds {
    private static SoundPool pool;
    private static int tick, pop;

    private Sounds() {
    }

    static void load(Context c, SharedPreferences prefs) {
        boolean on = prefs.getInt("sounds", 0) == 1;
        if (on == (pool != null)) return;
        if (!on) {
            pool.release();
            pool = null;
            return;
        }
        pool = new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build();
        tick = pool.load(c.getApplicationContext(), R.raw.tick, 1);
        pop = pool.load(c.getApplicationContext(), R.raw.pop, 1);
    }

    static void tick() {
        if (pool != null) pool.play(tick, 0.35f, 0.35f, 1, 0, 1);
    }

    static void pop() {
        if (pool != null) pool.play(pop, 0.5f, 0.5f, 1, 0, 1);
    }
}
