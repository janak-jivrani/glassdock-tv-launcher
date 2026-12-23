package app.glassdock;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashSet;
import java.util.Set;

/**
 * Keeps GlassDock in front of the TV's own home screen, which many TVs refuse to replace: it answers the Home key and
 * sends any other home screen that appears straight back here. It cannot read window content.
 */
public class HomeService extends AccessibilityService {
    static volatile boolean connected;
    /** Set after an update, which closes GlassDock and leaves the TV's own home screen in front. */
    static volatile boolean updated;

    private final Logic.Brake brake = new Logic.Brake();
    private final Set<String> homes = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean provisioned;

    @Override
    protected void onServiceConnected() {
        connected = true;
        homes.clear();
        for (ResolveInfo r : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DISABLED_COMPONENTS)) {
            String pkg = r.activityInfo.packageName;
            if (Logic.replaceable(pkg, getPackageName())) homes.add(pkg + "/" + r.activityInfo.name);
        }
        // After power-on the TV's own home screen is already up and sends no further event.
        if (SystemClock.elapsedRealtime() < 180_000 || updated) goHome();
        updated = false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (e.getPackageName() == null || e.getClassName() == null) return;
        if (Logic.replaces(e.getPackageName().toString(), e.getClassName().toString(), homes)) goHome();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_HOME || !ready()) return false;
        // Android waits half a second for this answer and then opens its own home screen. So answer first, act after.
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) main.post(this::goHome);
        return true;
    }

    /** False only during the TV's first setup, which must not be interrupted. Once true it stays true. */
    private boolean ready() {
        if (!provisioned) {
            provisioned = Settings.Global.getInt(getContentResolver(), Settings.Global.DEVICE_PROVISIONED, 1) == 1;
        }
        return provisioned;
    }

    private void goHome() {
        if (!ready() || !brake.allow(SystemClock.elapsedRealtime())) return;
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setClass(this, DockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (RuntimeException ignored) {
            // The TV's own home screen stays up; the next Home press tries again.
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        return super.onUnbind(intent);
    }

    /**
     * Switches the helper back on after Android dropped it: a force stop does that, and an app update can leave it
     * listed as on but dead. Needs WRITE_SECURE_SETTINGS, which only ADB can grant; without it nothing happens.
     *
     * Blocks for over a second, so call it off the main thread. Android must see the helper off before it is on again:
     * two writes in a row are read as no change at all.
     */
    static synchronized void repair(Context c) {
        if (connected || c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                != PackageManager.PERMISSION_GRANTED) return;
        ContentResolver cr = c.getContentResolver();
        String key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
        String me = new ComponentName(c, HomeService.class).flattenToString();
        try {
            Settings.Secure.putString(cr, key, Logic.disable(Settings.Secure.getString(cr, key), me));
            SystemClock.sleep(1200);
        } catch (RuntimeException ignored) {
            // Some firmware refuses the write even with the grant.
        }
        try {
            // Read again: another service may have been switched on during the pause.
            Settings.Secure.putString(cr, key, Logic.enable(Settings.Secure.getString(cr, key), me));
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (RuntimeException ignored) {
            // As above.
        }
    }
}
