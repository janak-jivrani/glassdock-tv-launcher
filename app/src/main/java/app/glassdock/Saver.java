package app.glassdock;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

/** Chooses the TV's screen saver. TVs offer no page for it, so this needs the permission the install script grants. */
final class Saver {
    private static final String KEY = "screensaver_components", BEFORE = "saver_before";

    private Saver() {
    }

    private static String me(Context c) {
        return new ComponentName(c, SaverService.class).flattenToString();
    }

    static boolean ours(Context c) {
        try {
            return me(c).equals(Settings.Secure.getString(c.getContentResolver(), KEY));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Remembers what was set before, so that going back restores exactly that, even "nothing chosen". */
    static boolean use(Context c, boolean ours) {
        if (ours == ours(c)) return true;
        SharedPreferences prefs = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
        try {
            String now = Settings.Secure.getString(c.getContentResolver(), KEY);
            if (ours) prefs.edit().putString(BEFORE, now).apply();
            return Settings.Secure.putString(c.getContentResolver(), KEY, ours ? me(c) : prefs.getString(BEFORE, null));
        } catch (RuntimeException e) {
            return false;
        }
    }

    static Intent start(Context c) {
        return new Intent(c, SaverActivity.class);
    }
}
