package app.glassdock;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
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

    private static volatile HomeService self;
    private volatile long sleepAt;
    private boolean warning;
    private View banner;
    private final Runnable hide = this::hideBanner;
    private final Runnable warn = () -> {
        warning = true;
        showBanner("The TV turns off in 1 minute", "Press any button to keep it on.");
    };
    private View warm;
    private int warmth;
    private boolean ticking;
    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            warmUp();
        }
    };
    /** Laid over the whole picture, from weak to strong. Dark, because a layer also lightens black. */
    private static final int[] WARM = {0x24A03C00, 0x38963700, 0x578C3200};
    private long lastHome;
    private final Runnable holding = () -> DockActivity.ask("key_hold");

    // Screen Time and Kids mode: which app is in front, since when, and whether the picture is on.
    private final java.util.Map<String, Boolean> isApp = new java.util.HashMap<>();
    private String front;
    private long since;
    private boolean dark, told, watching;
    private final Runnable minute = this::count;
    private final BroadcastReceiver power = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            count();
            String a = intent.getAction();
            dark = Intent.ACTION_SCREEN_OFF.equals(a) || Intent.ACTION_DREAMING_STARTED.equals(a);
            since = SystemClock.elapsedRealtime();
            front(front);
        }
    };
    private final Runnable off = () -> {
        setSleep(0);
        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    };
    /** Switched off by hand: a timer left over from today must not strike tomorrow. */
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            setSleep(0);
        }
    };

    @Override
    protected void onServiceConnected() {
        connected = true;
        self = this;
        Text.load(this);
        homes.clear();
        for (ResolveInfo r : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DISABLED_COMPONENTS)) {
            String pkg = r.activityInfo.packageName;
            if (Logic.replaceable(pkg, getPackageName())) homes.add(pkg + "/" + r.activityInfo.name);
        }
        // After power-on the TV's own home screen is already up and sends no further event.
        if (SystemClock.elapsedRealtime() < 180_000 || updated) goHome();
        updated = false;
        warmUp();
        if (!watching) {
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_DREAMING_STARTED);
            f.addAction(Intent.ACTION_DREAMING_STOPPED);
            registerReceiver(power, f);
            watching = true;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (e.getPackageName() == null || e.getClassName() == null) return;
        String pkg = e.getPackageName().toString(), cls = e.getClassName().toString();
        if (Logic.replaces(pkg, cls, homes)) goHome();
        else if (pkg.equals(getPackageName())) {
            if (cls.startsWith("app.glassdock.")) front(null);
        } else if (isApp(pkg)) {   // everything else, such as the keyboard or the volume, lies over the app
            front(pkg);
            guard();
        }
    }

    /** Something the owner opens, not a part of Android. */
    private boolean isApp(String pkg) {
        Boolean known = isApp.get(pkg);
        if (known == null) {
            PackageManager pm = getPackageManager();
            known = !DockActivity.HIDDEN.contains(pkg)
                    && (pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null);
            isApp.put(pkg, known);
        }
        return known;
    }

    private void front(String pkg) {
        count();
        front = pkg;
        main.removeCallbacks(minute);
        if (front != null && !dark && (Usage.on(this) || Kids.on(Kids.prefs(this)))) main.postDelayed(minute, 30_000);
    }

    /** Books the time since the last look, then looks again later while an app is in front. */
    private void count() {
        main.removeCallbacks(minute);
        long now = SystemClock.elapsedRealtime();
        int seconds = (int) Math.min(60, (now - since + 500) / 1000);
        if (front == null || dark) {
            since = now;
            return;
        }
        boolean usage = Usage.on(this), kids = Kids.on(Kids.prefs(this));
        if (seconds > 0) {
            since = now;
            if (usage) Usage.add(this, front, seconds);
            if (kids) Kids.use(Kids.prefs(this), seconds);
        }
        if (kids) guard();
        if (usage || kids) main.postDelayed(minute, 30_000);
    }

    /** Kids mode: closes apps that were not chosen, and every app when the day's time is over. */
    private void guard() {
        android.content.SharedPreferences p = Kids.prefs(this);
        if (front == null || !Kids.on(p)) return;
        int left = Kids.left(p);
        if (!Kids.allowed(p, front) || left == 0) {
            if (left == 0) DockActivity.ask("Time is up");
            goHome();
        } else if (left > 300) told = false;
        else if (!told) {
            told = true;
            showBanner("5 minutes left", "Then the apps close for today.");
            main.postDelayed(hide, 6000);
        }
    }

    /** Turns the TV off after some minutes; 0 cancels. Tells whether the timer can work here. */
    static boolean sleepAfter(int minutes) {
        if (self == null || Build.VERSION.SDK_INT < 28) return false;
        self.setSleep(minutes);
        return true;
    }

    /** Turns the TV off now, as the timer would. False without the helper. */
    static boolean sleepNow() {
        HomeService s = self;
        if (s == null || Build.VERSION.SDK_INT < 28) return false;
        s.off.run();
        return true;
    }

    /** Minutes until the TV turns off, or 0 when no timer runs. */
    static int sleepLeft() {
        HomeService s = self;
        return s == null || s.sleepAt == 0 ? 0
                : (int) Math.max(1, (s.sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000);
    }

    private void setSleep(int minutes) {
        main.removeCallbacks(warn);
        main.removeCallbacks(off);
        hideBanner();
        warning = false;
        if (sleepAt != 0) unregisterReceiver(screenOff);
        sleepAt = 0;
        if (minutes <= 0) return;
        sleepAt = SystemClock.elapsedRealtime() + minutes * 60_000L;
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        main.postDelayed(warn, (minutes - 1) * 60_000L);
        main.postDelayed(off, minutes * 60_000L);
    }

    /** Night Shift was changed. False without the helper, which alone may lay a colour over other apps. */
    static boolean shift() {
        HomeService s = self;
        if (s == null) return false;
        s.main.post(s::warmUp);
        return true;
    }

    /** Most TVs have no warm colours of their own that an app may switch on, so a see-through layer has to do. */
    private void warmUp() {
        if (self != this) return;
        if (Plan.SHIFT.daily(this) != ticking) {
            ticking = !ticking;
            if (ticking) {
                IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
                f.addAction(Intent.ACTION_TIME_CHANGED);
                f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
                f.addAction(Intent.ACTION_SCREEN_ON);
                registerReceiver(tick, f);
            } else unregisterReceiver(tick);
        }
        main.removeCallbacks(cooler);
        boolean on = Plan.SHIFT.on(this);
        int colour = on ? WARM[Logic.clamp(getSharedPreferences("dock_home", MODE_PRIVATE).getInt("shift_warmth", 1), 0, 2)] : 0;
        if (on && !ticking && Plan.SHIFT.picked(this) > 1) main.postDelayed(cooler, 60_000);
        if (colour == warmth) return;
        warmth = colour;
        WindowManager windows = getSystemService(WindowManager.class);
        try {
            if (warm != null) windows.removeView(warm);
            warm = null;
            if (!on) return;
            View v = new View(this);
            v.setBackgroundColor(colour);
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            p.windowAnimations = android.R.style.Animation_Toast;
            windows.addView(v, p);
            warm = v;
        } catch (RuntimeException refused) {
            warmth = 0;
        }
    }

    private final Runnable cooler = this::warmUp;

    private void showBanner(String title, String text) {
        hideBanner();
        View v = MacAlert.banner(this, title, text);
        float dp = getResources().getDisplayMetrics().density;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.RIGHT;
        p.x = Math.round(20 * dp);
        p.y = Math.round(40 * dp);
        try {
            getSystemService(WindowManager.class).addView(v, p);
            banner = v;
        } catch (RuntimeException ignored) {
            // Without the banner the timer still works.
        }
    }

    private void hideBanner() {
        main.removeCallbacks(hide);
        if (banner != null) getSystemService(WindowManager.class).removeView(banner);
        banner = null;
    }

    private Runnable colour;   // a coloured button is down in another app

    /** Coloured buttons held in an app. The app gets every press as well, for this only looks on. */
    private void colour(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() > 0) return;
        if (colour != null) main.removeCallbacks(colour);
        colour = null;
        String key = Logic.colour(e.getKeyCode());
        if (key == null || DockActivity.inFront || e.getAction() != KeyEvent.ACTION_DOWN) return;
        String what = getSharedPreferences("dock_home", MODE_PRIVATE).getString(key + "_hold", "");
        if (what.isEmpty()) return;
        colour = () -> {
            colour = null;
            if (Quick.is(what)) {
                if (Quick.run(this, what)) DockActivity.quick();
            } else {
                goHome();
                DockActivity.ask(key + "_hold");
            }
        };
        main.postDelayed(colour, 600);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        colour(e);
        if (warning && e.getAction() == KeyEvent.ACTION_DOWN) {
            main.post(() -> {
                setSleep(0);
                showBanner("Sleep timer is off", "The TV stays on.");
                main.postDelayed(hide, 3000);
            });
        }
        if (e.getKeyCode() != KeyEvent.KEYCODE_HOME || !ready()) return false;
        // Android waits half a second for this answer and then opens its own home screen. So answer first, act after.
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            main.post(this::goHome);
            main.postDelayed(holding, 700);
            boolean twice = e.getEventTime() - lastHome < 450;
            lastHome = twice ? 0 : e.getEventTime();
            if (twice) main.post(() -> DockActivity.ask("key_home2"));
        } else if (e.getAction() == KeyEvent.ACTION_UP) main.removeCallbacks(holding);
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
        self = null;
        setSleep(0);
        main.removeCallbacks(cooler);
        if (ticking) unregisterReceiver(tick);
        ticking = false;
        front = null;
        main.removeCallbacks(minute);
        if (watching) unregisterReceiver(power);
        watching = false;
        if (warm != null) getSystemService(WindowManager.class).removeView(warm);
        warm = null;
        warmth = 0;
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
