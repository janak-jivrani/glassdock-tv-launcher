package app.glassdock;

import android.content.SharedPreferences;
import android.os.SystemClock;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * A PIN before chosen apps, for apps opened from GlassDock. It keeps small children out; it is no protection against
 * somebody who opens the TV's own settings.
 */
final class Lock {
    static final int DIGITS = 4;
    private static final int TRIES = 5, WAIT = 30_000;
    private static int wrong;
    private static long until;

    private Lock() {
    }

    static boolean hasPin(SharedPreferences prefs) {
        return prefs.contains("pin");
    }

    static Set<String> locked(SharedPreferences prefs) {
        return new HashSet<>(prefs.getStringSet("locked", new HashSet<>()));
    }

    static boolean isLocked(SharedPreferences prefs, String pkg) {
        return hasPin(prefs) && prefs.getStringSet("locked", new HashSet<>()).contains(pkg);
    }

    static void toggle(SharedPreferences prefs, String pkg) {
        Set<String> set = locked(prefs);
        if (!set.remove(pkg)) set.add(pkg);
        prefs.edit().putStringSet("locked", set).apply();
    }

    static void setPin(SharedPreferences prefs, String pin) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        prefs.edit().putString("pin", hex(salt) + ":" + hash(pin, salt)).apply();
    }

    /** Seconds to wait after too many wrong tries, or 0. */
    static int waitSeconds() {
        return (int) Math.max(0, (until - SystemClock.elapsedRealtime() + 999) / 1000);
    }

    static boolean check(SharedPreferences prefs, String pin) {
        if (waitSeconds() > 0) return false;
        if (matches(prefs.getString("pin", ""), pin)) {
            wrong = 0;
            return true;
        }
        if (++wrong >= TRIES) {
            wrong = 0;
            until = SystemClock.elapsedRealtime() + WAIT;
        }
        return false;
    }

    static boolean matches(String saved, String pin) {
        int cut = saved.indexOf(':');
        if (cut <= 0) return false;
        byte[] salt = new byte[cut / 2];
        for (int i = 0; i < salt.length; i++) salt[i] = (byte) Integer.parseInt(saved.substring(2 * i, 2 * i + 2), 16);
        return MessageDigest.isEqual(hash(pin, salt).getBytes(), saved.substring(cut + 1).getBytes());
    }

    static String hash(String pin, byte[] salt) {
        try {
            return hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(
                    new PBEKeySpec(pin.toCharArray(), salt, 5000, 256)).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);   // every Android since 8 has it
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }
}
