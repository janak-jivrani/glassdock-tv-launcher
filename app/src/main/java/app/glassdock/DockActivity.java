package app.glassdock;

import android.app.Activity;
import java.io.IOException;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.InputStream;
import android.content.ContentUris;
import android.database.Cursor;
import android.provider.MediaStore;
import android.view.Display;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.os.StatFs;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.View;
import android.widget.FrameLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Desktop-style home screen: a glass Dock that magnifies around the focused icon, widgets in the centre and a
 * full-screen app grid. One custom view draws everything on a 1920x1080 canvas, and only while something moves,
 * so an idle home screen costs no CPU. Tiles shimmer until their icons are ready.
 */
public class DockActivity extends Activity {
    private static final String PREFS = "dock_home";
    private static final String KEY_DOCK = "dock";
    private static final String KEY_LOOK = "appearance";   // 0 automatic, 1 light, 2 dark
    private static final int MAX_DOCK = Logic.MAX_DOCK;
    private static final String KEY_WIDGETS = "widgets";
    private static final String KEY_WALLPAPER = "wallpaper";
    private static final String DEFAULT_WIDGETS = "clock,calendar,system";
    private static final String[] DEFAULT_DOCK = {
            "com.netflix.ninja", "com.google.android.youtube.tv", "com.amazon.amazonvideo.livingroom",
            "in.startv.hotstar", "com.sonyliv", "com.graymatrix.did",
            "com.mxtech.videoplayer.television", "org.videolan.vlc", "com.android.vending"};

    /** Parts of the TV that must stay installed but are no apps to open: Live TV is in Inputs, Settings in the Dock. */
    static final Set<String> HIDDEN = new HashSet<>(Arrays.asList("com.cltv.hybrid",
            "com.android.tv.settings", "com.smartdevice.dailyshortcut", "com.smartdevice.duplebluetooth"));

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private HomeView view;
    private SecondHand hand;
    private boolean trimmed, started;
    private final Runnable repair = () -> {
        if (!worker.isShutdown()) worker.execute(() -> HomeService.repair(getApplicationContext()));
    };
    private volatile Map<String, App> known = new LinkedHashMap<>();   // written by the worker only
    private SharedPreferences prefs;

    private final Runnable reload = this::loadApps;
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // An update sends removed, added and changed in a row: list the apps once, when they settle.
            view.removeCallbacks(reload);
            view.postDelayed(reload, 700);
        }
    };
    private long left;   // when the home screen was last left
    /** The TV goes to sleep or shows its screen saver: the Lock Screen has to be there before the picture is back. */
    private final BroadcastReceiver rest = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) || prefs.getInt("lock_saver", 1) == 1) lockUp();
        }
    };

    private void lockUp() {
        if (prefs.getInt("lock_on", 0) != 1) return;
        // Over an app it would only be in the way, unless a PIN is to guard the home screen.
        if (started || SystemClock.uptimeMillis() - left < 4000 || view.pinned()) view.lock();
    }

    static void saverEnded(Context c) {
        DockActivity home = alive.get();
        if (home != null && !home.isDestroyed() && home.prefs.getInt("lock_saver", 1) == 1 && home.prefs.getInt("lock_on", 0) == 1) {
            home.view.lock();
        }
    }

    private final BroadcastReceiver minute = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            view.refreshStatus();
        }
    };

    static final class App {
        final String pkg;
        final String label;
        final ComponentName component;
        volatile Bitmap icon;
        long updated;
        long shownAt;
        float x, y, size;   // where its icon was drawn last

        App(String pkg, String label, ComponentName component) {
            this.pkg = pkg;
            this.label = label;
            this.component = component;
        }
    }

    /** The one home screen alive. Android keeps one started as an app apart from one started by the Home button. */
    private static java.lang.ref.WeakReference<DockActivity> alive = new java.lang.ref.WeakReference<>(null);
    /** It gets the keys itself now, so the helper need not look for held buttons. */
    static volatile boolean inFront;

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
    }

    @Override
    protected void onPause() {
        inFront = false;
        super.onPause();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        DockActivity older = alive.get();
        if (older != null && !older.isDestroyed()) older.finishAndRemoveTask();
        alive = new java.lang.ref.WeakReference<>(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        Text.load(this);
        Look.load(prefs);
        Sounds.load(this, prefs);
        view = new HomeView(this);
        FrameLayout root = new FrameLayout(this);
        root.addView(view);
        hand = new SecondHand(this);
        root.addView(hand, new FrameLayout.LayoutParams(1, 1));
        setContentView(root);
        view.requestFocus();
        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(packages, f);
        IntentFilter sleep = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        sleep.addAction(Intent.ACTION_DREAMING_STARTED);
        registerReceiver(rest, sleep);
        if (SystemClock.elapsedRealtime() < 180_000 && prefs.getInt("lock_on", 0) == 1) view.lock();   // just switched on
        loadApps();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(minute, f);
        started = true;
        Notices.listener = view::noticed;
        view.wake();
        view.postDelayed(this::serve, 250);
        hand.invalidate();
        view.forgetStopped();
        view.refreshStatus();
        view.loadWallpaper();
        if (trimmed) {
            trimmed = false;
            loadApps();
        }
        view.removeCallbacks(repair);
        view.postDelayed(repair, 5000);
    }

    /** Memory is short and another app is in front: keep the Dock's icons, drop everything that can be redrawn. */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (view == null || view.isShown() && hasWindowFocus()) return;
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            trimmed = true;
            view.trim();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        left = SystemClock.uptimeMillis();
        Notices.listener = null;
        MacAlert.closeOpen();
        Spotlight.closeOpen();
        QuickLook.closeOpen();
        Sheet.closeOpen();
        unregisterReceiver(minute);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        unregisterReceiver(rest);
        view.removeCallbacks(reload);
        view.removeCallbacks(repair);
        worker.shutdownNow();
        super.onDestroy();
    }

    private static String wanted;

    /** A quick action was done from another app. */
    static void quick() {
        DockActivity home = alive.get();
        if (home != null && !home.isDestroyed()) home.view.changed();
    }

    /** Opens a window of the home screen as soon as that is in front: the Home button was held or pressed twice. */
    static void ask(String window) {
        wanted = window;
        DockActivity home = alive.get();
        if (home != null) home.view.postDelayed(home::serve, 200);   // Home itself closes windows first
    }

    private void serve() {
        String window = wanted;
        if (window == null || !started || isDestroyed()) return;
        wanted = null;
        if (view.locked) return;
        if (window.startsWith("key_")) view.press(window);
        else view.openTile(window);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        view.closeAll();
    }

    /** Lists the apps, shows them as shimmering tiles, then fills in the icons, the Dock's first. */
    private void loadApps() {
        if (worker.isShutdown()) return;
        worker.execute(() -> {
            PackageManager pm = getPackageManager();
            Map<String, App> found = new LinkedHashMap<>();
            for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
                boolean tv = category.equals(Intent.CATEGORY_LEANBACK_LAUNCHER);
                for (ResolveInfo r : pm.queryIntentActivities(
                        new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                    String pkg = r.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || found.containsKey(pkg) || HIDDEN.contains(pkg)) continue;
                    // System apps without a TV entry are phone screens nobody can use with a remote.
                    if (!tv && (r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                    App a = new App(pkg, String.valueOf(r.loadLabel(pm)), new ComponentName(pkg, r.activityInfo.name));
                    try {
                        a.updated = pm.getPackageInfo(pkg, 0).lastUpdateTime;
                    } catch (PackageManager.NameNotFoundException gone) {
                        continue;
                    }
                    found.put(pkg, a);
                }
            }
            List<App> all = new ArrayList<>(found.values());
            Collections.sort(all, (a, b) -> a.label.compareToIgnoreCase(b.label));
            List<App> dock = new ArrayList<>();
            for (String pkg : Logic.parse(prefs.getString(KEY_DOCK, TextUtils.join(",", DEFAULT_DOCK)),
                    found.keySet(), MAX_DOCK)) dock.add(found.get(pkg));
            if (dock.isEmpty() && !prefs.contains(KEY_DOCK)) {
                for (App a : all) if (dock.size() < 6) dock.add(a);
            }
            for (App a : all) {
                App old = known.get(a.pkg);
                if (old != null && old.updated == a.updated) a.icon = old.icon;
            }
            known = found;
            runOnUiThread(() -> view.setApps(all, dock));
            List<App> order = new ArrayList<>(dock);
            for (App a : all) if (!dock.contains(a)) order.add(a);
            for (App a : order) {
                if (a.icon != null) continue;
                if (Thread.currentThread().isInterrupted()) return;
                try {
                    a.icon = Icons.app(pm, a);
                } catch (Exception | OutOfMemoryError e) {
                    a.icon = Icons.letter(a.label);
                }
                view.postInvalidateOnAnimation();
            }
            // Reading the icons opened every app's resources; give that memory back at once.
            Runtime.getRuntime().gc();
        });
    }

    private void saveDock(List<App> dock) {
        if (Kids.on(prefs)) return;   // it shows a part of the Dock only
        List<String> names = new ArrayList<>();
        for (App a : dock) names.add(a.pkg);
        prefs.edit().putString(KEY_DOCK, TextUtils.join(",", names)).apply();
    }

    private boolean open(Intent intent) {
        return open(intent, null);
    }

    private boolean open(Intent intent, Bundle how) {
        // Pages of the TV's settings would pile up otherwise, and Back would lead to an older one instead of here.
        if (String.valueOf(intent.getAction()).startsWith("android.settings.")) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), how);
            return true;
        } catch (Exception e) {
            view.notice("Can't open this", "The TV did not let GlassDock open it.");
            return false;
        }
    }

    private void choosePicture() {
        withPictures(view::showPictures);
    }

    /** The same for Finder, which also shows videos. It opens with what it may see. */
    private void withMedia(Runnable then) {
        if (Media.allowed(this)) {
            then.run();
            return;
        }
        granted = then;
        requestPermissions(Media.permissions(), 3);
    }

    private Runnable granted;

    /** Asks for the pictures on the TV if need be, then goes on; without permission it says so. */
    private void withPictures(Runnable then) {
        if (Photos.allowed(this)) {
            then.run();
            return;
        }
        granted = then;
        requestPermissions(new String[]{Photos.permission()}, 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (results.length == 0) return;   // interrupted, for example by the Home button
        Runnable then = granted;
        granted = null;
        boolean some = false;
        for (int r : results) some |= r == PackageManager.PERMISSION_GRANTED;
        if (some) {
            if (then != null) then.run();
        } else view.notice("No access to pictures", "Allow it in App info to choose one.");
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 2 && result == RESULT_OK && data != null && data.getData() != null) view.restore(Files.read(this, data.getData()));
    }

    /** Icons drawn once into bitmaps: a rounded tile with its shadow baked in. */
    static final class Icons {
        static final int CORE = 184, PAD = 20, SIZE = CORE + 2 * PAD;

        static Path squircle(float left, float top, float size) {
            Path p = new Path();
            float r = size / 2f, cx = left + r, cy = top + r;
            for (int i = 0; i < 96; i++) {
                double t = 2 * Math.PI * i / 96, c = Math.cos(t), s = Math.sin(t);
                float x = cx + r * (float) (Math.signum(c) * Math.pow(Math.abs(c), 0.4));
                float y = cy + r * (float) (Math.signum(s) * Math.pow(Math.abs(s), 0.4));
                if (i == 0) p.moveTo(x, y);
                else p.lineTo(x, y);
            }
            p.close();
            return p;
        }

        /** A tile of the given content (CORE x CORE) on a plate, with shadow and a light upper edge. */
        private static Bitmap tile(Bitmap content, int plateTop, int plateBottom) {
            return tile(content, plateTop, plateBottom, Look.icons);
        }

        private static Bitmap tile(Bitmap content, int plateTop, int plateBottom, int style) {
            if (style != IconStyle.DEFAULT) {
                int[] px = new int[CORE * CORE];
                content.getPixels(px, 0, CORE, 0, 0, CORE, CORE);
                px = IconStyle.symbol(px, CORE, Glyphs.mix(plateTop, plateBottom, 0.5f), style, Look.accent);
                content.setPixels(px, 0, CORE, 0, 0, CORE, CORE);
                plateTop = IconStyle.PLATES[style][0];
                plateBottom = IconStyle.PLATES[style][1];
            }
            Bitmap out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Path shape = squircle(PAD, PAD, CORE);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x58000000);
            p.setMaskFilter(new BlurMaskFilter(8, BlurMaskFilter.Blur.NORMAL));
            c.save();
            if (style == IconStyle.CLEAR) c.clipOutPath(shape);   // glass shows what is behind it, not its shadow
            c.translate(0, 6);
            c.drawPath(shape, p);
            c.restore();
            p.setMaskFilter(null);
            p.setColor(Color.WHITE);
            p.setShader(new LinearGradient(0, PAD, 0, PAD + CORE, plateTop, plateBottom, Shader.TileMode.CLAMP));
            c.drawPath(shape, p);
            if (content != null) {
                BitmapShader s = new BitmapShader(content, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                m.setTranslate(PAD, PAD);
                s.setLocalMatrix(m);
                p.setShader(s);
                c.drawPath(shape, p);
            }
            p.setShader(new LinearGradient(0, PAD, 0, PAD + CORE, new int[]{0x80FFFFFF, 0x12FFFFFF, 0x4DFFFFFF}, null,
                    Shader.TileMode.CLAMP));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2);
            c.drawPath(shape, p);
            if (content != null) content.recycle();
            return gpu(out);
        }

        /** Moves a finished picture to the graphics memory, where it is drawn from; the first copy goes. */
        private static Bitmap gpu(Bitmap b) {
            Bitmap there = b.copy(Bitmap.Config.HARDWARE, false);
            if (there == null) return b;
            b.recycle();
            return there;
        }

        static Bitmap app(PackageManager pm, App a) throws PackageManager.NameNotFoundException {
            Drawable d = pm.getApplicationIcon(a.pkg);
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            if (d instanceof AdaptiveIconDrawable) {
                AdaptiveIconDrawable ad = (AdaptiveIconDrawable) d;
                int over = CORE / 4;   // an adaptive layer is 108 dp with the middle 72 dp showing
                for (Drawable layer : new Drawable[]{ad.getBackground(), ad.getForeground()}) {
                    if (layer == null) continue;
                    layer.setBounds(-over, -over, CORE + over, CORE + over);
                    layer.draw(c);
                }
                return tile(core, 0xFFFFFFFF, 0xFFE6E6EC);
            }
            d.setBounds(0, 0, CORE, CORE);
            d.draw(c);
            int e = CORE / 12, f = CORE - 1 - e;
            boolean full = Color.alpha(core.getPixel(e, e)) > 200 && Color.alpha(core.getPixel(f, e)) > 200
                    && Color.alpha(core.getPixel(e, f)) > 200 && Color.alpha(core.getPixel(f, f)) > 200;
            if (full) return tile(core, 0xFFFFFFFF, 0xFFE6E6EC);
            core.eraseColor(Color.TRANSPARENT);
            int inset = CORE / 9;
            d.setBounds(inset, inset, CORE - inset, CORE - inset);
            d.draw(c);
            return tile(core, 0xFFFFFFFF, 0xFFE6E6EC);
        }

        static Bitmap letter(String label) {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            p.setTextSize(96);
            p.setTextAlign(Paint.Align.CENTER);
            String s = label.isEmpty() ? "?" : label.substring(0, 1).toUpperCase(Locale.getDefault());
            new Canvas(core).drawText(s, CORE / 2f, CORE / 2f + 34, p);
            return tile(core, 0xFF6E7BFF, 0xFF3A3FC4);
        }

        private static void shadow(Paint p) {
            p.setShadowLayer(4, 0, 3, 0x40000000);
        }

        private static LinearGradient fade(float top, float bottom, int from, int to) {
            return new LinearGradient(0, top, 0, bottom, from, to, Shader.TileMode.CLAMP);
        }

        /** All apps: a search field over six small tiles. */
        static Bitmap launchpad() {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            p.setShadowLayer(4, 0, 3, 0x26000000);
            p.setShader(fade(36, 68, 0xFFB4B4B8, 0xFFC4C4C8));
            c.drawRoundRect(29, 36, 155, 68, 16, 16, p);
            p.clearShadowLayer();
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(3);
            c.drawCircle(46, 50.5f, 7, p);
            c.drawLine(51.5f, 56, 57, 61.5f, p);
            p.setStyle(Paint.Style.FILL);
            int[] colors = {0xFF08A5FF, 0xFF34C94A, 0xFFFF3563, 0xFFFF951C, 0xFFA953DC, 0xFF9A9A9E};
            for (int i = 0; i < 6; i++) {
                float x = 34 + (i % 3) * 43.5f, y = 81 + (i / 3) * 40;
                p.setColor(Color.WHITE);
                p.setShader(fade(y, y + 29, colors[i], Glyphs.mix(colors[i], 0xFF000000, 0.08f)));
                p.setShadowLayer(4, 0, 3, 0x30000000);
                c.drawRoundRect(x, y, x + 29, y + 29, 7, 7, p);
            }
            return tile(core, 0xFFFFFFFF, 0xFFF1F1F3);
        }

        static Bitmap inputs() {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            p.setShader(fade(60, 126, 0xFFFFFFFF, 0xFFD6EAFF));
            p.setPathEffect(new android.graphics.CornerPathEffect(9));
            shadow(p);
            Path plug = new Path();
            plug.moveTo(32, 62);
            plug.lineTo(152, 62);
            plug.lineTo(152, 97);
            plug.lineTo(129, 123);
            plug.lineTo(55, 123);
            plug.lineTo(32, 97);
            plug.close();
            c.drawPath(plug, p);
            p.setPathEffect(null);
            p.setShader(null);
            p.clearShadowLayer();
            p.setColor(0xFF0085FA);
            c.drawRoundRect(54, 80, 130, 92, 6, 6, p);
            return tile(core, 0xFF1496FF, 0xFF007EF5);
        }

        /** Finder: a white folder on blue. */
        static Bitmap finder() {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Glyphs.symbol(new Canvas(core), "Finder", 30, 28, 124, 0xFFFFFFFF);
            return tile(core, 0xFF4FC3FF, 0xFF0A7BF0);
        }

        /** Settings: a fine cogwheel with three spokes in front of a smaller one. */
        static Bitmap settings() {
            return settings(Look.icons);
        }

        static Bitmap settings(int style) {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float m = CORE / 2f;
            p.setColor(Color.WHITE);
            p.setShader(fade(m - 46, m + 46, 0xFFC2C2C5, 0xFFAEAEB2));
            shadow(p);
            c.drawPath(wheel(m, 38, 44, 32, 25), p);
            p.setShader(fade(m - 73, m + 73, 0xFFF4F4F5, 0xFFD6D6D9));
            Path front = wheel(m, 66, 74, 40, 53);
            for (int i = 0; i < 3; i++) {
                Path spoke = new Path();
                spoke.moveTo(m, m - 7);
                spoke.lineTo(m + 56, m - 4.5f);
                spoke.lineTo(m + 56, m + 4.5f);
                spoke.lineTo(m, m + 7);
                spoke.close();
                Matrix turn = new Matrix();
                turn.setRotate(i * 120, m, m);
                spoke.transform(turn);
                front.op(spoke, Path.Op.UNION);
            }
            Path hub = new Path();
            hub.addCircle(m, m, 11, Path.Direction.CW);
            front.op(hub, Path.Op.UNION);
            hub.reset();
            hub.addCircle(m, m, 5, Path.Direction.CW);
            front.op(hub, Path.Op.DIFFERENCE);
            c.drawPath(front, p);
            return tile(core, 0xFF9B9BA0, 0xFF76767B, style);
        }

        private static Path wheel(float m, float inner, float outer, int teeth, float hole) {
            Path p = new Path(), h = new Path();
            Glyphs.cog(p, m, m, inner, outer, teeth);
            h.addCircle(m, m, hole, Path.Direction.CW);
            p.op(h, Path.Op.DIFFERENCE);
            return p;
        }
    }

    /** A slider in Settings: Left and Right move it. */
    private static final class Slide {
        final int most;
        final String low, high;
        final java.util.function.IntConsumer set;
        int at;

        Slide(int at, int most, String low, String high, java.util.function.IntConsumer set) {
            this.at = at;
            this.most = most;
            this.low = low;
            this.high = high;
            this.set = set;
        }
    }

    private static final class Popup {
        final String title;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        final StringBuilder marks = new StringBuilder();
        final List<Object> icons = new ArrayList<>();   // the name of a glyph, an app, a picture, or null
        int focus;
        boolean stays;   // a list of switches: OK flips one and leaves the panel open
        Runnable back;   // where Back leads from a panel inside a panel; null closes it

        Popup(String title) {
            this.title = title;
        }

        /** Gives the entry added last an icon of its own instead of the one belonging to its name. */
        void icon(Object icon) {
            icons.set(icons.size() - 1, icon);
        }

        // A page of the Settings window has more than a menu: cards, values, sliders, and words under its name.
        boolean page;
        String section;   // the entry of the sidebar this page belongs to; null for a page inside a page
        String about;
        final List<Pane.Group> groups = new ArrayList<>(Collections.singletonList(new Pane.Group(0, null, null, 0, 0)));
        final java.util.Map<Integer, String> values = new java.util.HashMap<>();
        final java.util.Map<Integer, Slide> slides = new java.util.HashMap<>();
        Pane pane;

        void group(String head) {
            grid(head, null, 0, 0);
        }

        void grid(String head, String side, float w, float h) {
            groups.add(new Pane.Group(labels.size(), head, side, w, h));
        }

        /** The present value of the entry added last. */
        void value(String value) {
            values.put(labels.size() - 1, value);
        }

        final Set<Integer> lines = new HashSet<>();

        /** A line before the next entry; only menus of the menu bar show it. */
        void line() {
            lines.add(labels.size());
        }

        boolean hasIcons() {
            for (Object icon : icons) if (icon != null) return true;
            return false;
        }

        void add(String label, Runnable action) {
            add(label, action, ' ');
        }

        /** {@code mark}: a tick for a chosen entry, an arrow for one that leads on, '!' for one that removes. */
        void add(String label, Runnable action, char mark) {
            labels.add(label);
            actions.add(action);
            marks.append(mark);
            icons.add(Glyphs.has(label) ? label : null);
        }
    }

    /** The sweeping second hand and its hub, for a clock scaled by {@code k}. */
    private static void drawSecond(Canvas c, float cx, float cy, float k, float a, Paint p) {
        // Seconds are the same in every time zone, so the clock's own milliseconds are enough.
        float turn = System.currentTimeMillis() % 60000 / 60000f * 360;
        int alpha = Math.round(255 * Math.max(0, Math.min(1, a)));
        c.save();
        c.translate(cx, cy);
        c.scale(k, k);
        c.rotate(turn);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(7.5f);
        p.setColor(0xFFFF8C00);
        p.setAlpha(alpha);
        c.drawLine(0, 23, 0, -153, p);
        c.drawCircle(0, 0, 8, p);
        p.setColor(0xFFE8E8E8);
        p.setAlpha(alpha);
        c.drawCircle(0, 0, 3.7f, p);
        c.restore();
    }

    /** Only as big as the clock, so its steady movement redraws that square and not the whole screen. */
    private final class SecondHand extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        SecondHand(Context context) {
            super(context);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (view.covered) return;   // the next invalidate comes when the cover goes away
            drawSecond(c, getWidth() / 2f, getHeight() / 2f, getWidth() / 400f, 1, p);
            if (started) postInvalidateDelayed(40);
        }
    }

    private final class HomeView extends View {
        private static final int W = 1920, H = 1080;
        private static final float ICON = 92, GAP = 16, BAR = 128, EDGE = 30, FOOT = 18;
        private static final int BOTTOM = 0, LEFT = 1, RIGHT = 2;
        private static final int COLS = 7, ROWS = 4;
        private static final float CELL_W = 236, CELL_H = 218, GRID_TOP = 140;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint icons = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint blur = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint shimmer = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path unit = Icons.squircle(0, 0, 100);
        private final Path scratch = new Path();
        private final Matrix matrix = new Matrix();
        private final LinearGradient sweep = new LinearGradient(0, 0, 520, 0,
                new int[]{0x26FFFFFF, 0x26FFFFFF, 0x80FFFFFF, 0x26FFFFFF, 0x26FFFFFF},
                new float[]{0, 0.3f, 0.5f, 0.7f, 1}, Shader.TileMode.CLAMP);
        private final Typeface regular = getResources().getFont(R.font.inter_regular);
        private final Typeface medium = getResources().getFont(R.font.inter_medium);
        private final Typeface bold = getResources().getFont(R.font.inter_semibold);
        private Bitmap padIcon = Icons.launchpad(), inputIcon = Icons.inputs(), gearIcon = Icons.settings(), findIcon = Icons.finder();

        /**
         * The glass: samples the softened wallpaper through a lens. Near the rim the picture bends inwards as in a
         * thick pane, colours gain a little depth, and light catches the edges facing the top left and bottom right.
         */
        private static final String LENS =
                "uniform shader img; uniform float4 box; uniform float rad; uniform float a;"
                + "layout(color) uniform half4 tint;"
                + "float sd(float2 p) { float2 q = abs(p) - box.zw + rad;"
                + "  return length(max(q, float2(0))) + min(max(q.x, q.y), 0.0) - rad; }"
                + "half4 main(float2 c) { float2 p = c - box.xy; float d = -sd(p);"
                + "  float2 g = float2(sd(p + float2(1, 0)) - sd(p - float2(1, 0)),"
                + "    sd(p + float2(0, 1)) - sd(p - float2(0, 1))); g = g / max(length(g), 0.001);"
                + "  float e = clamp(1.0 - d / 40.0, 0.0, 1.0); float bend = e * e * e * 90.0;"
                + "  half3 col = half3(img.eval(c - g * bend).r, img.eval(c - g * bend * 0.92).g,"
                + "    img.eval(c - g * bend * 0.84).b);"
                + "  half lum = dot(col, half3(0.3, 0.59, 0.11)); col = mix(half3(lum), col, 1.25);"
                + "  col = mix(col, tint.rgb, tint.a);"
                + "  float face = abs(dot(g, float2(-0.6, -0.8)));"
                + "  float rim = smoothstep(3.2, 0.6, d) * (0.18 + 0.62 * face) + e * e * e * 0.16 * face;"
                + "  col = clamp(col + half3(rim), 0.0, 1.0);"
                + "  half k = half(clamp(d + 0.5, 0.0, 1.0) * a); return half4(col * k, k); }";
        private final Paint lensPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RuntimeShader lens;
        private int barInk = 0xFFFFFFFF;

        private RenderNode still;
        private boolean stillDirty = true;
        private Bitmap photo;                       // what the Photos widget shows
        private String photoFor = "";

        private String[] notice;
        private App noticeIcon;
        private String spoken = "";
        private Bitmap frosted;
        private boolean onSearch;
        // The Settings window: the sidebar with its chosen entry (-1: the search field), and the page beside it.
        private String section = "General";
        private int sideAt;
        private boolean inSide, wantSide, grabbed;   // grabbed: Left and Right move the slider
        private float sideScroll, paneScroll, paneIn = 1;
        private Popup drop;       // the pop-up menu of one entry
        private long flipAt;      // when a switch was last thrown
        private final Runnable peek = this::peek;
        private long noticeAt;

        private Bitmap wallpaper;
        private String wallpaperKind = "";
        // Colours of the current appearance; applyLook sets them all together.
        private boolean dark = true;
        private int fg, fgDim, track, widgetTint, dockTint, tipTint, popupTint, padTint, edge;
        private List<App> all = new ArrayList<>(), dock = new ArrayList<>();
        private boolean loaded;
        private List<Spaces.Space> spaces = Spaces.parse(prefs.getString("spaces", ""));
        private List<String> widgets = savedWidgets();
        private List<App> whole = new ArrayList<>();   // also the apps that Kids mode hides
        private RenderNode leaving;                    // the widgets of the desktop that slides away
        private float slide;                           // how far the desktops still have to go, from -1 to 1
        private Bitmap oldWallpaper;
        private long wallpaperAt, spaceAt, lastKey;
        private final Set<String> opened = new LinkedHashSet<>();   // the app opened last stands last

        // How the Dock looks; applyDock reads it from the settings.
        private int side;
        private float wish = 1, mag = 0.72f;
        private boolean autoHide, tucked;
        private float hide;
        private final Runnable tuck = this::tuckAway;

        private List<Folders.Folder> folders = Folders.parse(prefs.getString("folders", ""));
        private List<Object> tiles = new ArrayList<>();   // what the app grid shows: folders first, then apps
        private Folders.Folder folder;                    // the open one, or null
        private int dockFocus = 1, gridFocus;
        private float dockPos = 1, gridScroll, pad, popupIn, popupW, popupH, fromX, fromY;
        // The menu bar: its menus and signs, the open one (-1: none), and the chosen row.
        private List<Popup> bar = new ArrayList<>();
        private final float[] barX = new float[8], barW = new float[8];
        private int barAt = -1, barRow;
        private float barIn;
        private boolean padOpen, held, covered;
        private Popup popup, fading;
        private Object bounce;
        private long bounceAt, lastFrame;

        private String time = "", date = "", memory = "", storage = "";
        private float memoryUsed, storageUsed;
        private int wifiBars = -1;
        private boolean online;
        private Calendar now = Calendar.getInstance();

        HomeView(Context context) {
            super(context);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setDefaultFocusHighlightEnabled(false);
            shimmer.setShader(sweep);
            applyLook();
            applyDock();
        }

        // ---- state -------------------------------------------------------------------------------------------

        // What the Dock shows from one end to the other: Finder and all apps, the chosen apps, the last few others that
        // were opened, folders, Inputs and Settings. The words stand for GlassDock's own places.
        private List<Object> slots = new ArrayList<>(Arrays.asList("Apps", "Inputs", "Settings"));
        private int recentFrom = 1, restFrom = 1;   // where the second and the third part begin
        private boolean bounces, dots, recents, finder;
        private float focusMid;                     // where the chosen icon was drawn last
        private Focus focusNow;
        private static final int RECENTS = 3, DOCK_FOLDERS = 4;

        int items() {
            return slots.size();
        }

        /** Lists the Dock anew; the remote stays on what it was on. */
        private void arrangeDock() {
            Object at = slots.get(Logic.clamp(dockFocus, 0, slots.size() - 1));
            List<Object> out = new ArrayList<>();
            if (finder && !Kids.on(prefs)) out.add("Finder");
            out.add("Apps");
            int first = out.size();
            out.addAll(dock);
            recentFrom = out.size();
            List<App> last = new ArrayList<>();
            if (recents) for (String pkg : opened) for (App a : all) if (a.pkg.equals(pkg) && indexInDock(a) < 0) last.add(0, a);
            out.addAll(last.subList(0, Math.min(RECENTS, last.size())));
            restFrom = out.size();
            for (String name : dockFolders()) for (Folders.Folder f : folders) {
                if (f.name.equals(name) && !out.contains(f) && !inside(f).isEmpty()) out.add(f);
            }
            out.add("Inputs");
            out.add("Settings");
            slots = out;
            int same = -1;
            for (int i = 0; i < out.size() && loaded; i++) {
                Object o = out.get(i);
                if (o.equals(at) || o instanceof App && at instanceof App && ((App) o).pkg.equals(((App) at).pkg)) same = i;
            }
            boolean start = dockPos == 1 && dockFocus == 1 && !moved;
            dockFocus = start ? first : same >= 0 ? same : Logic.clamp(dockFocus, 0, out.size() - 1);
            if (start) dockPos = dockFocus;
            invalidate();
        }

        private boolean moved;   // the remote was used

        private List<String> dockFolders() {
            List<String> out = new ArrayList<>();
            for (String hex : prefs.getString("dock_folders", "").split(",")) if (!hex.isEmpty()) out.add(Widgets.unhex(hex));
            return out;
        }

        private void saveDockFolders(List<String> names) {
            List<String> out = new ArrayList<>();
            for (String name : names) out.add(Widgets.hex(name));
            prefs.edit().putString("dock_folders", TextUtils.join(",", out)).apply();
            arrangeDock();
        }

        /** Puts a folder into the Dock or takes it out; false when there is no room left. */
        private boolean dockFolder(Folders.Folder f) {
            List<String> names = dockFolders();
            names.removeIf(n -> folders.stream().noneMatch(x -> x.name.equals(n)));   // folders that are gone
            if (!names.remove(f.name)) {
                if (names.size() >= DOCK_FOLDERS) return false;
                names.add(f.name);
            }
            saveDockFolders(names);
            return true;
        }

        void setApps(List<App> apps, List<App> docked) {
            // Keep icons already drawn, so an install or update never flashes the whole Dock.
            for (App a : apps) for (App old : whole) if (old.pkg.equals(a.pkg)) {
                if (a.icon != null) a.shownAt = old.shownAt;
            }
            whole = apps;
            if (Kids.on(prefs)) {
                apps = new ArrayList<>(apps);
                apps.removeIf(a -> !Kids.allowed(prefs, a.pkg));
                docked.removeIf(a -> !Kids.allowed(prefs, a.pkg));
            }
            all = apps;
            dock = docked;
            arrange();
            arrangeDock();
            loaded = true;
        }

        void closeAll() {
            closePad();
            MacAlert.closeOpen();
            Spotlight.closeOpen();
            QuickLook.closeOpen();
            Sheet.closeOpen();
            popup = null;
            drop = null;
            removeCallbacks(peek);
            barAt = -1;
            invalidate();
        }

        /** Lists what the app grid shows now: everything, or the apps of the open folder. */
        private void arrange() {
            List<Object> out = new ArrayList<>();
            if (folder != null && !folders.contains(folder)) folder = null;
            for (Folders.Folder f : folders) if (folder == null && !inside(f).isEmpty()) out.add(f);
            Collections.sort(out, (a, b) -> ((Folders.Folder) a).name.compareToIgnoreCase(((Folders.Folder) b).name));
            if (folder != null) out.addAll(inside(folder));
            else for (App a : all) if (Folders.of(folders, a.pkg) == null) out.add(a);
            if (folder != null && out.isEmpty()) {
                folder = null;
                arrange();
                return;
            }
            tiles = out;
            gridFocus = Logic.clamp(gridFocus, 0, Math.max(0, tiles.size() - 1));
        }

        private List<App> inside(Folders.Folder f) {
            List<App> out = new ArrayList<>();
            for (App a : all) if (f.apps.contains(a.pkg)) out.add(a);
            return out;
        }

        private void openFolder(Folders.Folder f) {
            Folders.Folder left = folder;
            folder = f;
            gridFocus = 0;
            arrange();
            if (f == null && left != null) gridFocus = Math.max(0, tiles.indexOf(left));
            gridScroll = 0;
            invalidate();
        }

        private void saveFolders() {
            prefs.edit().putString("folders", Folders.format(folders)).apply();
            arrange();
            arrangeDock();
            invalidate();
        }

        private void applyDock() {
            side = Logic.clamp(prefs.getInt("dock_side", BOTTOM), BOTTOM, RIGHT);
            wish = new float[]{0.8f, 1, 1.2f}[Logic.clamp(prefs.getInt("dock_size", 1), 0, 2)];
            mag = new float[]{0, 0.36f, 0.72f}[Logic.clamp(prefs.getInt("dock_zoom", 0), 0, 2)];
            autoHide = prefs.getInt("dock_hide", 0) == 1;
            bounces = prefs.getInt("dock_bounce", 1) == 1;
            dots = prefs.getInt("dock_dots", 1) == 1;
            recents = prefs.getInt("dock_recent", 1) == 1;
            finder = prefs.getInt("dock_finder", 1) == 1;
            arrangeDock();
            stillDirty = true;
            wake();
            placeHand();
            invalidate();
        }

        /** Shows the Dock again and, when it should hide by itself, starts counting anew. */
        void wake() {
            removeCallbacks(tuck);
            if (tucked) invalidate();
            tucked = false;
            if (autoHide) postDelayed(tuck, 5000);
        }

        private void tuckAway() {
            if (popup != null || padOpen || barAt >= 0 || !hasWindowFocus()) {
                wake();
                return;
            }
            tucked = true;
            invalidate();
        }

        private float[] spot(int i) {
            return spot(i, widgets.size());
        }

        private float[] spot(int i, int n) {
            return Logic.widget(i, n, side, Logic.clamp(prefs.getInt("widget_place", 1), 0, 8),
                    new float[]{0.6f, 0.8f, 1}[Logic.clamp(prefs.getInt("widget_size", 0), 0, 2)]);
        }

        /** Light or dark: the owner's choice, or by the clock (light from 7 to 18). */
        private void applyLook() {
            int look = prefs.getInt(KEY_LOOK, 0), h = now.get(Calendar.HOUR_OF_DAY);
            stillDirty = true;
            dark = Logic.dark(look, h);
            fg = dark ? 0xFFFFFFFF : 0xFF1C1C1E;
            fgDim = dark ? 0xB3FFFFFF : 0xB31C1C1E;
            track = dark ? 0x33FFFFFF : 0x241C1C1E;
            widgetTint = dark ? 0x66101218 : 0x80FFFFFF;
            dockTint = dark ? 0x33101218 : 0x4DFFFFFF;
            tipTint = dark ? 0xE62A2C38 : 0xF2F7F7FA;
            popupTint = dark ? 0xA6181A22 : 0xB3F7F7FA;
            padTint = dark ? 0x66080A18 : 0x59FFFFFF;
            edge = Look.contrast ? dark ? 0xFFFFFFFF : 0xFF3A3A3C : dark ? 0x47FFFFFF : 0xB3FFFFFF;
            if (Look.contrast) fgDim = dark ? 0xF0FFFFFF : 0xF01C1C1E;
        }

        void trim() {
            for (App a : whole) if (indexInDock(a) < 0) {
                a.icon = null;
                a.shownAt = 0;
            }
            wallpaper = oldWallpaper = null;
            photo = null;
            photoFor = "";
            Wallpapers.forget();
            wallpaperKind = "";
        }

        /** The glass, its colours or the size of text have changed. */
        private void relook() {
            Look.load(prefs);
            applyLook();
            invalidate();
        }

        private void setLook(int look) {
            prefs.edit().putInt(KEY_LOOK, look).apply();
            applyLook();
            loadWallpaper();
            invalidate();
        }

        void refreshStatus() {
            now.setTimeInMillis(System.currentTimeMillis());
            applyLook();
            loadWallpaper();
            Locale loc = Locale.getDefault();
            time = DateFormat.getTimeFormat(getContext()).format(now.getTime());
            date = DateFormat.format(DateFormat.getBestDateTimePattern(loc, "EEE d MMM"), now).toString();
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            getSystemService(ActivityManager.class).getMemoryInfo(mi);
            memoryUsed = 1f - (float) mi.availMem / mi.totalMem;
            stillDirty = true;
            placeHand();
            song.run();
            if (showing("photos")) loadPhoto();
            if (showing("weather") || showing("forecast")) Weather.refresh(getContext(), () -> post(this::moveWidgets));
            memory = String.format(loc, "%.1f GB free", mi.availMem / 1e9);
            try {
                StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
                storageUsed = 1f - (float) fs.getAvailableBytes() / fs.getTotalBytes();
                storage = String.format(loc, "%.1f GB free", fs.getAvailableBytes() / 1e9);
            } catch (IllegalArgumentException e) {
                storage = "";
            }
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            online = caps != null;
            wifiBars = -1;
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                int rssi = caps.getSignalStrength();
                wifiBars = rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED || rssi > -60 ? 3 : rssi > -72 ? 2 : 1;
            }
            invalidate();
            checkFocus();
        }

        /** Reads the picture whose turn it is, off the main thread. */
        private void loadPhoto() {
            String turn = Photos.slot(getContext()) + "/" + prefs.getInt("photos_from", 0);
            if (turn.equals(photoFor) || worker.isShutdown()) return;
            photoFor = turn;
            worker.execute(() -> {
                Bitmap b = Photos.square(getApplicationContext(), Photos.slot(getContext()), 480);
                post(() -> {
                    if (!turn.equals(photoFor)) return;
                    photo = b;
                    stillDirty = true;
                    invalidate();
                    Sheet.changed();
                });
            });
        }

        /** Pictures came or went: the widget looks again. */
        private void newPhotos() {
            photoFor = "";
            if (showing("photos")) loadPhoto();
        }

        /** Paints the wallpaper off the main thread: pale blue hills in light mode, violet ones in dark mode. */
        void loadWallpaper() {
            boolean night = dark;
            String choice = Wallpapers.choice(getContext());
            String kind = Wallpapers.stamp(getContext(), choice, night);
            if (kind.equals(wallpaperKind) || worker.isShutdown()) return;
            wallpaperKind = kind;
            worker.execute(() -> {
                Bitmap b;
                try {
                    b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
                } catch (OutOfMemoryError e) {
                    return;   // the plain background colour stays
                }
                Canvas c = new Canvas(b);
                Wallpapers.draw(getContext(), c, choice, night);
                Bitmap half = Bitmap.createScaledBitmap(b, 960, 540, true);
                Bitmap a = Bitmap.createScaledBitmap(half, 480, 270, true), z = Bitmap.createScaledBitmap(half, 240, 135, true);
                Bitmap clear = frost(a, 3), soft = frost(z, 7);
                a.recycle();
                z.recycle();
                BitmapShader sharp = new BitmapShader(clear, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR);
                Matrix vm = new Matrix();
                vm.setScale(W / 480f, H / 270f);
                sharp.setLocalMatrix(vm);
                if (Build.VERSION.SDK_INT >= 33) sharp.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                long light = 0;
                for (int x = 0; x < 240; x++) light += Math.round(255 * Color.luminance(soft.getPixel(x, 3)));
                int ink = light / 240 > 110 ? 0xFF1C1C1E : 0xFFFFFFFF;
                BitmapShader s = new BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix m = new Matrix();
                m.setScale(W / 240f, H / 135f);
                s.setLocalMatrix(m);
                Bitmap gpu = b.copy(Bitmap.Config.HARDWARE, false);
                Bitmap shown = gpu != null ? gpu : b;
                if (gpu != null) b.recycle();   // the GPU has its own copy; this one held 8 MB
                half.recycle();
                post(() -> {
                    oldWallpaper = wallpaper;
                    wallpaperAt = SystemClock.uptimeMillis();
                    wallpaper = shown;
                    stillDirty = true;
                    blur.setShader(s);
                    frosted = soft;
                    barInk = ink;
                    if (Build.VERSION.SDK_INT >= 33) {
                        if (lens == null) lens = new RuntimeShader(LENS);
                        lens.setInputShader("img", sharp);
                    }
                    invalidate();
                });
            });
        }

        private void setWallpaper(String id) {
            prefs.edit().putString(Spaces.key(KEY_WALLPAPER, prefs.getInt("space", 1)), id).apply();
            wallpaperKind = "";
            loadWallpaper();
        }

        private void showWallpapers(int focus) {
            Popup p = page("Wallpaper", focus);
            p.add("Screen saver", () -> showSaver(0), '\u203a');
            p.add("Slideshow", () -> showSlides(0), '\u203a');
            p.value(Wallpapers.choice(getContext()).equals(Wallpapers.SLIDES) ? "On" : "Off");
            List<String> files = Wallpapers.files(getContext()), ids = new ArrayList<>();
            java.util.Map<Integer, String> later = new java.util.LinkedHashMap<>();   // pictures still to be read
            float w = 234, h = 176;
            p.grid("Dynamic wallpapers", null, w, h);
            for (String place : Wallpapers.sets(files)) {
                later.put(p.labels.size(), Wallpapers.pick(files, place, 12));
                paper(p, place, Wallpapers.SET + place, "My picture");
            }
            if (files.isEmpty()) paper(p, "Dynamic", Wallpapers.DYNAMIC, Wallpapers.thumb(Wallpapers.DYNAMIC, dark));
            p.grid("Your photos", null, w, h);
            String add = "Add photo\u2026";
            p.add(add, DockActivity.this::choosePicture);
            p.icon("Pictures on this TV");
            String phone = "From phone\u2026";
            p.add(phone, () -> openPhone(() -> showWallpapers(0)));
            p.icon("Send from phone");
            if (new File(getExternalFilesDir(null), "wallpaper-light.jpg").exists()) {
                later.put(p.labels.size(), "../wallpaper-light.jpg");
                paper(p, "My wallpaper", "own", "My wallpaper");
            }
            if (new File(getExternalFilesDir(null), "wallpaper-picked.jpg").exists()) {
                later.put(p.labels.size(), "../wallpaper-picked.jpg");
                paper(p, "My picture", "picked", "My picture");
            }
            p.grid("Pictures", null, w, h);
            for (String file : files) {
                if (Wallpapers.isNight(files, file)) continue;
                later.put(p.labels.size(), file);
                paper(p, Wallpapers.title(file), Wallpapers.FILE + file, "My picture");
            }
            if (files.isEmpty()) {   // whoever has a folder of pictures wants those, not the painted ones
                for (int i = 0; i < Wallpapers.IDS.length; i++) {
                    paper(p, Wallpapers.NAMES[i], Wallpapers.IDS[i], Wallpapers.thumb(Wallpapers.IDS[i], dark));
                }
            }
            show(p);
            if (!later.isEmpty() && !worker.isShutdown()) worker.execute(() -> {
                for (java.util.Map.Entry<Integer, String> e : later.entrySet()) {
                    if (popup != p) return;   // another page is open by now
                    Bitmap b = Wallpapers.small(getContext(), e.getValue());
                    if (b != null) post(() -> {
                        p.icons.set(e.getKey(), b);
                        invalidate();
                    });
                }
            });
        }

        private void paper(Popup p, String name, String id, Object icon) {
            int at = p.labels.size();
            p.add(name, () -> {
                setWallpaper(id);
                showWallpapers(at);
            }, id.equals(Wallpapers.choice(getContext())) ? '\u2713' : ' ');
            p.icon(icon);
        }

        private void showSlides(int focus) {
            section = "Wallpaper";
            Popup p = panel("Slideshow", focus, to(section, "Slideshow"));
            boolean on = Wallpapers.choice(getContext()).equals(Wallpapers.SLIDES);
            p.add(on ? "On" : "Start now", () -> slides(() -> {
                setWallpaper(Wallpapers.SLIDES);
                showSlides(0);
            }), on ? '\u2713' : ' ');
            p.group(null);
            choice(p, "Change picture", "slides_every", 1, Photos.EVERY, this::loadWallpaper, () -> showSlides(1));
            p.add("Pictures from", () -> showSource(() -> showSlides(2)), '\u203a');
            show(p);
        }

        /** Where the slideshow and the screen saver take their pictures from. */
        private void showSource(Runnable back) {
            int now = Photos.source(getContext());
            Popup p = panel("Pictures from", now, back);
            p.add("Pictures on this TV", () -> withPictures(() -> setSource(Photos.TV, back)), now == Photos.TV ? '\u2713' : ' ');
            p.add("Wallpapers folder", () -> setSource(Photos.FOLDER, back), now == Photos.FOLDER ? '\u2713' : ' ');
            show(p);
        }

        private void setSource(int from, Runnable back) {
            prefs.edit().putInt("slides_from", from).apply();
            loadWallpaper();
            showSource(back);
        }

        /** Goes on only when there are pictures to show, else says what to do. */
        private void slides(Runnable then) {
            Runnable look = () -> {
                if (!worker.isShutdown()) worker.execute(() -> {
                    boolean none = Photos.list(getContext()).isEmpty();
                    post(() -> {
                        if (none) notice("No pictures found", "Send one to the TV or plug in a USB drive.");
                        else then.run();
                    });
                });
            };
            if (Photos.source(getContext()) == Photos.TV) withPictures(look);
            else look.run();
        }

        /** The newest pictures on the TV and its USB drives. The chosen one is copied, so the original may go. */
        void showPictures() {
            if (worker.isShutdown()) return;
            worker.execute(() -> {
                Popup p = panel("Pictures on this TV", 0, () -> showWallpapers(0));
                Uri table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                try (Cursor q = getContentResolver().query(table, new String[]{MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME}, null, null,
                        MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                    while (q != null && q.moveToNext() && p.labels.size() < 100) {
                        Uri uri = ContentUris.withAppendedId(table, q.getLong(0));
                        String name = q.getString(1);
                        p.add(name == null ? "Picture" : name, () -> pick(uri));
                        p.icon("My picture");
                    }
                } catch (RuntimeException e) {
                    p.labels.clear();   // no permission, or the media store is not ready
                }
                runOnUiThread(() -> {
                    if (p.labels.isEmpty()) notice("No pictures found", "Send one to the TV or plug in a USB drive.");
                    else show(p);
                });
            });
        }

        /** {@code uri}: an address, or a file that came from the phone and may go afterwards. */
        private void pick(Object uri) {
            worker.execute(() -> {
                boolean done = false;
                File to = new File(getExternalFilesDir(null), "wallpaper-picked.jpg"), part = new File(to + ".part");
                try {
                    Bitmap b = Photos.read(getContext(), uri, W, H);
                    if (b != null) {
                        try (OutputStream out = new FileOutputStream(part)) {
                            done = b.compress(Bitmap.CompressFormat.JPEG, 92, out);
                        }
                        b.recycle();
                        done &= part.renameTo(to);
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    done = false;
                }
                boolean ok = done;
                if (uri instanceof File) ((File) uri).delete();
                runOnUiThread(() -> {
                    if (ok) setWallpaper("picked");
                    else notice("Can't use this picture", "The file is damaged or of an unknown kind.");
                });
            });
        }

        /** Three box blurs, which together look like a wide Gaussian: the frosted glass behind every panel. */
        private Bitmap frost(Bitmap in, int rad) {
            int w = in.getWidth(), h = in.getHeight();
            int[] src = new int[w * h], dst = new int[w * h];
            in.getPixels(src, 0, w, 0, 0, w, h);
            for (int pass = 0; pass < 6; pass++) {
                boolean across = pass % 2 == 0;
                int lines = across ? h : w, len = across ? w : h, step = across ? 1 : w, jump = across ? w : 1;
                for (int l = 0; l < lines; l++) for (int i = 0; i < len; i++) {
                    int red = 0, green = 0, blue = 0;
                    for (int d = -rad; d <= rad; d++) {
                        int v = src[l * jump + Math.max(0, Math.min(len - 1, i + d)) * step];
                        red += v >> 16 & 255;
                        green += v >> 8 & 255;
                        blue += v & 255;
                    }
                    int n = 2 * rad + 1;
                    dst[l * jump + i * step] = 0xFF000000 | red / n << 16 | green / n << 8 | blue / n;
                }
                int[] swap = src;
                src = dst;
                dst = swap;
            }
            return Bitmap.createBitmap(src, w, h, Bitmap.Config.ARGB_8888);
        }

        // ---- drawing -----------------------------------------------------------------------------------------

        private float ease(float from, float to, float k) {
            float v = from + (to - from) * k;
            return Math.abs(to - v) < 0.002f ? to : v;
        }

        @Override
        protected void onDraw(Canvas c) {
            long t = SystemClock.uptimeMillis();
            float dt = Math.min(48, Math.max(1, t - lastFrame)) / 1000f;
            lastFrame = t;
            float k = Look.still ? 1 : 1 - (float) Math.exp(-dt * 15);
            dockPos = ease(dockPos, dockFocus, k);
            pad = ease(pad, padOpen ? 1 : 0, k);
            popupIn = ease(popupIn, popup != null ? 1 : 0, k);
            barIn = ease(barIn, barAt >= 0 ? 1 : 0, k);
            hide = ease(hide, tucked ? 1 : 0, k);
            int maxRow = Math.max(0, (tiles.size() + COLS - 1) / COLS - ROWS);
            float wantScroll = Math.max(0, Math.min(maxRow, gridFocus / COLS - 1));
            gridScroll = ease(gridScroll, wantScroll, k);
            boolean moving = dockPos != dockFocus || pad != (padOpen ? 1 : 0) || gridScroll != wantScroll
                    || popupIn != (popup != null ? 1 : 0) || barIn != (barAt >= 0 ? 1 : 0) || hide != (tucked ? 1 : 0);

            c.save();
            c.scale(getWidth() / (float) W, getHeight() / (float) H);
            float blend = oldWallpaper == null ? 1 : Math.min(1, (t - wallpaperAt) / 420f);
            if (blend >= 1) oldWallpaper = null;
            else {
                c.drawBitmap(oldWallpaper, 0, 0, null);
                moving = true;
            }
            icons.setAlpha(Math.round(255 * blend));
            if (wallpaper != null) c.drawBitmap(wallpaper, 0, 0, blend < 1 ? icons : null);
            else c.drawColor(dark ? 0xFF10142A : 0xFFC5E4FB);
            slide = Look.still ? 0 : ease(slide, 0, k * 0.7f);
            moving |= slide != 0;

            if (locked) {
                drawLock(c);
                c.restore();
                if (!covered) {
                    covered = true;
                    hand.invalidate();
                }
                if (moving) postInvalidateOnAnimation();
                return;
            }

            // The sweep crosses the whole screen, so every waiting tile lights up in one pass.
            matrix.setTranslate((t % 1500) / 1500f * (W + 1040) - 780, 0);
            sweep.setLocalMatrix(matrix);

            if (pad < 1) {
                drawMenuBar(c, 1 - pad);
                c.save();
                c.translate(slide * W, 0);
                drawStill(c, 1 - pad);
                if (slide == 0) leaving = null;
                else if (leaving != null && c.isHardwareAccelerated()) {
                    c.translate(slide > 0 ? -W : W, 0);
                    c.drawRenderNode(leaving);
                }
                c.restore();
                moving |= drawSpaces(c, t, 1 - pad);
                moving |= drawDock(c, t);
            }
            // While something covers the widgets the hand is drawn here, beneath it, instead of by its own view.
            boolean over = pad > 0 || popupIn > 0 || barIn > 0 || slide != 0;
            int at = clockAt();
            if (over && pad < 1 && at >= 0) {
                float[] box = spot(at);
                drawSecond(c, slide * W + box[0] + box[2] / 2, box[1] + box[2] / 2, box[2] / 400, 1 - pad, paint);
            }
            if (over != covered) {
                covered = over;
                hand.invalidate();
            }
            big = Look.text;   // the widgets and the menu bar keep their size
            if (pad > 0) moving |= drawPad(c, t);
            Popup shown = popup != null ? popup : fading;
            if (popupIn > 0 && shown != null) moving |= shown.page ? drawWindow(c, shown, k) : drawPopup(c, shown, k);
            else fading = null;
            if (barIn > 0) drawMenu(c);
            if (notice != null) moving |= drawNotice(c);
            big = 1;
            c.restore();
            if (moving || !loaded) postInvalidateOnAnimation();
        }

        private int fade(int color, float a) {
            return (color & 0xFFFFFF) | (Math.round((color >>> 24) * Math.max(0, Math.min(1, a))) << 24);
        }

        private float big = 1;   // how much larger text is drawn now

        private void glass(Canvas c, RectF r, float radius, float a, int tint) {
            tint = Look.tint(tint);
            if (Build.VERSION.SDK_INT >= 33 && lens != null) {
                lens.setFloatUniform("box", r.centerX(), r.centerY(), r.width() / 2, r.height() / 2);
                lens.setFloatUniform("rad", radius);
                lens.setFloatUniform("a", a);
                lens.setColorUniform("tint", tint);
                lensPaint.setShader(lens);
                c.drawRect(r, lensPaint);
                if (Look.contrast) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(2.5f);
                    paint.setColor(fade(edge, a));
                    c.drawRoundRect(r, radius, radius, paint);
                }
                paint.setStyle(Paint.Style.FILL);
                return;
            }
            if (blur.getShader() != null) {
                blur.setAlpha(Math.round(255 * a));
                c.drawRoundRect(r, radius, radius, blur);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fade(tint, a));
            c.drawRoundRect(r, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f);
            paint.setColor(fade(edge, a));
            c.drawRoundRect(r, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void label(Canvas c, String s, float x, float y, float size, Typeface face, int color,
                           Paint.Align align) {
            s = Text.t(s);
            text.setTypeface(face);
            text.setTextSize(size * big);
            text.setColor(color);
            text.setTextAlign(align);
            c.drawText(s, x, y, text);
        }

        private String fit(String s, float size, Typeface face, float width) {
            s = Text.t(s);
            text.setTypeface(face);
            text.setTextSize(size * big);
            return TextUtils.ellipsize(s, text, width, TextUtils.TruncateAt.END).toString();
        }

        private void drawMenuBar(Canvas c, float a) {
            float left = 30;
            barX[0] = left;
            barW[0] = 66;
            pill(c, 0, a);
            Glyphs.symbol(c, "GlassDock", left + 16, 14, 34, fade(barInk, a));
            left += barW[0];
            for (int i = 1; i < MENUS; i++) {
                Typeface face = i == 1 ? bold : medium;
                String s = fit(i == 1 ? nameAt(dockFocus) : i == 2 ? "View" : "Go", 26, face, 420);
                barX[i] = left;
                barW[i] = text.measureText(s) + 36;
                pill(c, i, a);
                label(c, s, left + 18, 41, 26, face, fade(barInk, a), Paint.Align.LEFT);
                left += barW[i];
            }
            float x = W - 48;
            text.setTypeface(medium);
            text.setTextSize(26);
            barW[7] = text.measureText(date + "   " + time) + 36;
            barX[7] = x - barW[7] + 18;
            pill(c, 7, a);
            label(c, date + "   " + time, x, 40, 26, medium, fade(barInk, a), Paint.Align.RIGHT);
            x -= text.measureText(date + "   " + time) + 46;
            barX[6] = x - 33;
            barW[6] = 66;
            pill(c, 6, a);
            barX[5] = x - 92;
            barW[5] = 60;
            pill(c, 5, a);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(4);
            for (int i = 1; i <= 3; i++) {
                boolean on = online && (wifiBars < 0 || i <= wifiBars);
                paint.setColor(fade(on ? barInk : barInk & 0x59FFFFFF, a));
                rect.set(x - i * 8, 42 - i * 8, x + i * 8, 42 + i * 8);
                if (i > 1) c.drawArc(rect, 225, 90, false, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fade(online ? barInk : barInk & 0x59FFFFFF, a));
            c.drawCircle(x, 40, 4, paint);
            Glyphs.symbol(c, "Control Center", x - 78, 16, 32, fade(barInk, a));
            int news = Notices.count();
            String many = news == 0 ? "" : news > 99 ? "99+" : String.valueOf(news);
            text.setTypeface(medium);
            text.setTextSize(24);
            float wide = text.measureText(many) + (news == 0 ? -4 : 4);
            barW[4] = wide + 58;
            barX[4] = x - 94 - barW[4];
            if (news > 0 || barAt >= 0) {   // without news the bell shows only while the remote is up here
                pill(c, 4, a);
                Glyphs.symbol(c, "Notifications", barX[4] + 14, 16, 30, fade(barInk, a));
                if (news > 0) label(c, many, x - 108, 40, 24, medium, fade(barInk, a), Paint.Align.RIGHT);
            }
            if (focusNow != null) {
                Glyphs.symbol(c, focusNow.icon(), (news > 0 || barAt >= 0 ? barX[4] : x - 94) - 36, 17, 28, fade(barInk, a));
            }
        }

        /**
         * The widgets change once a minute at most, so they are drawn into a layer of their own and reused: the Dock's
         * animation then costs one texture instead of three panes of glass and sixty numbers per frame.
         */
        private void drawStill(Canvas c, float a) {
            if (Build.VERSION.SDK_INT < 29 || !c.isHardwareAccelerated()) {
                drawWidgets(c, a);
                return;
            }
            if (still == null) still = new RenderNode("widgets");
            if (stillDirty || !still.hasDisplayList()) {
                still.setPosition(40, 80, 1880, side == BOTTOM ? 850 : 1050);
                still.setUseCompositingLayer(true, null);
                Canvas rec = still.beginRecording();
                rec.translate(-40, -80);
                drawWidgets(rec, 1);
                still.endRecording();
                stillDirty = false;
            }
            still.setAlpha(a);
            c.drawRenderNode(still);
        }

        private void drawWidgets(Canvas c, float a) {
            for (int i = 0; i < widgets.size(); i++) {
                float[] at = spot(i);
                drawOne(c, shown(widgets.get(i)), at[0], at[1], at[2], a, false);
                if (Stacks.is(widgets.get(i))) drawPile(c, widgets.get(i), at, a);
            }
        }

        /** One widget with its pane; flat panes are for the gallery, which is a pane of glass itself. */
        private void drawOne(Canvas c, String id, float x, float y, float size, float a, boolean flat) {
            rect.set(x, y, x + size, y + size);
            if (id.equals("clock")) {
                c.save();
                c.translate(x, y);
                c.scale(size / 100, size / 100);
                paint.setShader(new LinearGradient(0, 0, 0, 100, dark ? 0xFF48484C : 0xFFFFFFFF,
                        dark ? 0xFF1E1E20 : 0xFFEDEDED, Shader.TileMode.CLAMP));
                paint.setAlpha(Math.round(255 * a));
                c.drawPath(unit, paint);
                paint.setShader(null);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(0.5f);
                paint.setColor(fade(dark ? 0x59FFFFFF : 0xFFFFFFFF, a));
                c.drawPath(unit, paint);
                paint.setStyle(Paint.Style.FILL);
                c.restore();
            } else if (Weather.is(id)) {
                Weather w = Weather.now(getContext());
                int[] sky = Weather.sky(w == null ? 0 : Weather.kind(w.code), w == null ? !dark : w.day);
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new LinearGradient(0, y, 0, y + size, sky[0], sky[1], Shader.TileMode.CLAMP));
                paint.setAlpha(Math.round(255 * a));
                c.drawRoundRect(rect, 76 * size / 400, 76 * size / 400, paint);
                paint.setShader(null);
            } else if (id.equals("photos") && photo != null) {
                android.graphics.BitmapShader s = new android.graphics.BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                matrix.setScale(size / photo.getWidth(), size / photo.getWidth());
                matrix.postTranslate(x, y);
                s.setLocalMatrix(matrix);
                fill(c, s, 76 * size / 400, a);
            } else if (id.equals("playing") && Notices.playing() != null) {
                int top = Notices.tint() != 0 ? Notices.tint() : 0xFFFA3E54;   // the red of Music without a cover
                fill(c, new LinearGradient(0, y, 0, y + size, top, Glyphs.mix(top, 0xFF000000, 0.45f), Shader.TileMode.CLAMP), 76 * size / 400, a);
            } else if (flat) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(dark ? 0x2EFFFFFF : 0x99FFFFFF);
                c.drawRoundRect(rect, 76 * size / 400, 76 * size / 400, paint);
            } else glass(c, rect, 76 * size / 400, a, widgetTint);
            c.save();
            c.translate(x, y);
            c.scale(size / 400, size / 400);
            drawWidget(c, id, a);
            c.restore();
        }

        /** Fills the pane of a widget, which {@code rect} holds, with a picture or a run of colours. */
        private void fill(Canvas c, Shader with, float radius, float a) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(with);
            paint.setAlpha(Math.round(255 * a));
            c.drawRoundRect(rect, radius, radius, paint);
            paint.setShader(null);
        }

        private void drawWidget(Canvas c, String id, float a) {
            Locale loc = Locale.getDefault();
            switch (id) {
                case "clock": drawClock(c, 200, 200, a); break;
                case "calendar": drawCalendar(c, 0, 0, 400, a); break;
                case "system": drawSystem(c, 0, 0, 400, a); break;
                case "date":
                    label(c, DateFormat.format("EEEE", now).toString().toUpperCase(loc), 200, 96, 30, bold,
                            fade(0xFFFF453A, a), Paint.Align.CENTER);
                    label(c, String.valueOf(now.get(Calendar.DAY_OF_MONTH)), 200, 270, 180, medium, fade(fg, a),
                            Paint.Align.CENTER);
                    label(c, DateFormat.format("MMMM yyyy", now).toString(), 200, 340, 30, regular, fade(fgDim, a),
                            Paint.Align.CENTER);
                    break;
                case "memory": bigRing(c, memoryUsed, 0xFF30D158, "Memory", memory, a); break;
                case "storage": bigRing(c, storageUsed, 0xFF0A84FF, "Storage", storage, a); break;
                case "moon": drawMoon(c, a); break;
                case "world": drawWorld(c, a); break;
                case "network":
                    centre(c, !online ? "Offline" : wifiBars < 0 ? "Wired" : "Wi-Fi", !online ? "No connection"
                            : wifiBars < 0 ? "Connected" : wifiBars == 3 ? "Strong signal"
                            : wifiBars == 2 ? "Good signal" : "Weak signal", 72, a);
                    break;
                case "uptime": {
                    long min = SystemClock.elapsedRealtime() / 60000;
                    centre(c, min < 60 ? min + "m" : min < 2880 ? min / 60 + "h" : min / 1440 + "d",
                            "Since restart", 120, a);
                    break;
                }
                case "binary": drawBinary(c, a); break;
                case "weather": drawWeather(c, a); break;
                case "forecast": drawForecast(c, a); break;
                case "playing": drawPlaying(c, a); break;
                case "photos":
                    loadPhoto();
                    if (photo != null) break;
                    Glyphs.draw(c, "Photos", 145, 86, 110, fade(0xFFFFFFFF, a));
                    label(c, "No pictures yet", 200, 256, 31, medium, fade(fg, a), Paint.Align.CENTER);
                    label(c, fit("Send some from your phone", 24, regular, 350), 200, 298, 24, regular, fade(fgDim, a), Paint.Align.CENTER);
                    break;
                case "apps": centre(c, String.valueOf(all.size()), "Installed apps", 150, a); break;
                case "android": centre(c, Build.VERSION.RELEASE, "Android", 150, a); break;
                case "model": centre(c, Build.MODEL, Build.MANUFACTURER, 60, a); break;
                case "cores":
                    centre(c, String.valueOf(Runtime.getRuntime().availableProcessors()), "Processor cores", 150, a);
                    break;
                case "screen": {
                    Display.Mode m = getWindowManager().getDefaultDisplay().getMode();
                    centre(c, m.getPhysicalWidth() + "\u00d7" + m.getPhysicalHeight(),
                            Math.round(m.getRefreshRate()) + " Hz", 60, a);
                    break;
                }
                default: {
                    float full = Widgets.ring(id, now);
                    if (full >= 0) {
                        int color = id.equals("day") ? 0xFFFF9F0A : id.equals("weekring") ? 0xFF64D2FF
                                : id.equals("monthring") ? 0xFFFF375F : id.equals("year") ? 0xFFBF5AF2 : 0xFF30D158;
                        String name = id.equals("day") ? "Today" : id.equals("weekring") ? "This week"
                                : id.equals("monthring") ? DateFormat.format("MMMM", now).toString()
                                : id.equals("year") ? String.valueOf(now.get(Calendar.YEAR))
                                : now.get(Calendar.YEAR) / 10 * 10 + "s";
                        bigRing(c, full, color, name, Math.round((1 - full) * 100) + "% left", a);
                        break;
                    }
                    String[] t = Widgets.text(id, now, DateFormat.is24HourFormat(getContext()));
                    if (t == null) break;
                    if (t[1].isEmpty()) paragraph(c, t[0], a);
                    else centre(c, t[0], t[1], t[0].length() <= 3 ? 150 : t[0].length() <= 5 ? 118 : 76, a);
                    break;
                }
            }
        }

        /** The minute that decides which widget of a stack is up. */
        private String shown(String id) {
            return Stacks.shown(id, System.currentTimeMillis() / 60_000,
                    Stacks.EVERY[Logic.clamp(prefs.getInt("stack_every", 2), 0, Stacks.EVERY.length - 1)]);
        }

        /** Where the analog clock stands now, or -1. */
        private int clockAt() {
            for (int i = 0; i < widgets.size(); i++) if (shown(widgets.get(i)).equals("clock")) return i;
            return -1;
        }

        /** On this desktop, also inside a stack. */
        private boolean showing(String id) {
            return Stacks.flat(widgets).contains(id);
        }

        /** Dots at the right edge of a stack: how many widgets it has and which one is up. */
        private void drawPile(Canvas c, String id, float[] at, float a) {
            List<String> parts = Stacks.parts(id);
            int up = parts.indexOf(shown(id));
            boolean sky = Weather.is(shown(id));   // blue in both looks
            float k = at[2] / 400, y = at[1] + at[2] / 2 - (parts.size() - 1) * 9 * k;
            for (int i = 0; i < parts.size(); i++) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(fade(sky ? i == up ? 0xFFFFFFFF : 0x66FFFFFF : i == up ? fg : track, a));
                c.drawCircle(at[0] + at[2] - 13 * k, y + i * 18 * k, 4.6f * k, paint);
            }
        }

        private String degrees(double celsius) {
            return Weather.degrees(celsius, prefs.getInt("weather_unit", 0) == 1);
        }

        /** What a weather widget says while it has nothing to show. */
        private void noWeather(Canvas c, float a) {
            boolean city = !Weather.cityName(getContext()).isEmpty();
            Weather.sign(c, paint, 1, true, 200, 150, 120, Math.round(255 * a));
            label(c, city ? "Weather" : "Choose a city", 200, 278, 34, medium, fade(0xFFFFFFFF, a), Paint.Align.CENTER);
            label(c, city ? online ? "Asking\u2026" : "Offline" : "Settings, Widgets, Weather", 200, 320, 24, regular,
                    fade(0xD9FFFFFF, a), Paint.Align.CENTER);
        }

        private void drawWeather(Canvas c, float a) {
            Weather w = Weather.now(getContext());
            if (w == null) {
                noWeather(c, a);
                return;
            }
            int white = fade(0xFFFFFFFF, a);
            label(c, fit(Weather.cityName(getContext()), 34, medium, 320), 40, 74, 34, medium, white, Paint.Align.LEFT);
            label(c, degrees(w.temp), 36, 188, 112, regular, white, Paint.Align.LEFT);
            Weather.sign(c, paint, Weather.kind(w.code), w.day, 312, 152, 100, Math.round(255 * a));
            label(c, fit(Weather.name(w.code), 32, medium, 320), 40, 304, 32, medium, white, Paint.Align.LEFT);
            if (w.high.length > 0) {
                label(c, "\u2191 " + degrees(w.high[0]) + "   \u2193 " + degrees(w.low[0]), 40, 350, 30, medium, white, Paint.Align.LEFT);
            }
        }

        private void drawForecast(Canvas c, float a) {
            Weather w = Weather.now(getContext());
            if (w == null) {
                noWeather(c, a);
                return;
            }
            int white = fade(0xFFFFFFFF, a), dim = fade(0xBFFFFFFF, a);
            for (int i = 0; i < w.dates.length; i++) {
                float y = 76 + i * 66;
                Calendar day = Widgets.day(w.dates[i].replace("-", ""));
                label(c, i == 0 ? "Today" : day == null ? "" : DateFormat.format("EEE", day).toString(), 38, y, 28, medium, white,
                        Paint.Align.LEFT);
                Weather.sign(c, paint, Weather.kind(w.codes[i]), true, 196, y - 10, 54, Math.round(255 * a));
                label(c, degrees(w.low[i]), 296, y, 28, medium, dim, Paint.Align.RIGHT);
                label(c, degrees(w.high[i]), 366, y, 28, medium, white, Paint.Align.RIGHT);
            }
        }

        /** Cover, title and how far it is, on the colour of the cover. */
        private void drawPlaying(Canvas c, float a) {
            if (Notices.playing() == null) {
                Glyphs.draw(c, "Now Playing", 145, 74, 110, fade(0xFFFFFFFF, a));
                label(c, Notices.allowed() ? "Nothing is playing" : "Now Playing is off", 200, 244, 31, medium, fade(fg, a), Paint.Align.CENTER);
                if (!Notices.allowed()) label(c, fit("Allow it in Notifications", 24, regular, 350), 200, 286, 24, regular, fade(fgDim, a), Paint.Align.CENTER);
                return;
            }
            Bitmap art = Notices.art();
            c.save();
            scratch.reset();
            scratch.addRoundRect(36, 36, 216, 216, 24, 24, Path.Direction.CW);
            c.clipPath(scratch);
            if (art != null) {
                rect.set(36, 36, 216, 216);
                icons.setAlpha(Math.round(255 * a));
                c.drawBitmap(art, null, rect, icons);
            } else {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(fade(0x33FFFFFF, a));
                c.drawRect(36, 36, 216, 216, paint);
                Glyphs.symbol(c, "Now Playing", 71, 71, 110, fade(0xFFFFFFFF, a));
            }
            c.restore();
            int white = fade(0xFFFFFFFF, a), soft = fade(0xBFFFFFFF, a);
            Glyphs.symbol(c, Notices.isPlaying() ? "Pause" : "Start now", 306, 44, 54, white);
            label(c, fit(Notices.title(), 31, bold, 328), 36, 268, 31, bold, white, Paint.Align.LEFT);
            label(c, fit(Notices.artist(), 26, regular, 328), 36, 304, 26, regular, soft, Paint.Align.LEFT);
            long length = Notices.length(), at = Notices.position();
            if (length <= 0) return;   // live, or the app does not tell
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fade(0x4DFFFFFF, a));
            c.drawRoundRect(36, 326, 364, 334, 4, 4, paint);
            paint.setColor(white);
            c.drawRoundRect(36, 326, 36 + Math.max(8, 328f * at / length), 334, 4, 4, paint);
            label(c, Media.length((int) (at / 1000)), 36, 364, 21, regular, soft, Paint.Align.LEFT);
            label(c, "-" + Media.length((int) ((length - at) / 1000)), 364, 364, 21, regular, soft, Paint.Align.RIGHT);
        }

        /** Moves the bar of Now Playing on while it can be seen. */
        private final Runnable song = new Runnable() {
            @Override
            public void run() {
                removeCallbacks(this);
                if (!started || !Notices.isPlaying() || Notices.length() <= 0 || !showing("playing")) return;
                stillDirty = true;
                invalidate();
                postDelayed(this, 5000);
            }
        };

        /** Hours, tens and units of minutes as columns of dots, the lowest dot worth one. */
        private void drawBinary(Canvas c, float a) {
            int h = now.get(Calendar.HOUR_OF_DAY), m = now.get(Calendar.MINUTE);
            int[] digits = {h / 10, h % 10, m / 10, m % 10};
            for (int x = 0; x < 4; x++) {
                for (int bit = 0; bit < 4; bit++) {
                    boolean on = (digits[x] >> bit & 1) == 1;
                    paint.setColor(fade(on ? Look.accent : track, a));
                    c.drawCircle(80 + x * 80, 290 - bit * 66, 24, paint);
                }
                label(c, String.valueOf(digits[x]), 80 + x * 80, 362, 28, regular, fade(fgDim, a), Paint.Align.CENTER);
            }
        }

        /** Wraps a few words over the tile, in the largest size that fits. */
        private void paragraph(Canvas c, String text, float a) {
            text = Text.t(text);
            paint.setTypeface(medium);
            List<String> lines = new ArrayList<>();
            float size = 56;
            for (; size >= 24; size -= 4) {
                paint.setTextSize(size);
                lines.clear();
                String line = "";
                for (String word : text.split(" ")) {
                    String longer = line.isEmpty() ? word : line + " " + word;
                    if (line.isEmpty() || paint.measureText(longer) <= 330) line = longer;
                    else {
                        lines.add(line);
                        line = word;
                    }
                }
                lines.add(line);
                boolean fits = lines.size() * size * 1.25f <= 330;
                for (String l : lines) fits &= paint.measureText(l) <= 330;
                if (fits) break;
            }
            size = Math.max(24, size);
            float step = size * 1.25f, y = 200 - (lines.size() - 1) * step / 2 + size * 0.36f;
            for (String l : lines) {
                label(c, fit(l, size, medium, 340), 200, y, size, medium, fade(fg, a), Paint.Align.CENTER);
                y += step;
            }
        }

        private void centre(Canvas c, String big, String small, float size, float a) {
            text.setTypeface(medium);
            text.setTextSize(size);
            size = Math.max(40, Math.min(size, size * 350 / Math.max(1, text.measureText(Text.t(big)))));   // long words shrink
            label(c, fit(big, size, medium, 360), 200, 214 + size * 0.18f, size, medium, fade(fg, a),
                    Paint.Align.CENTER);
            label(c, fit(small, 30, regular, 350), 200, 320, 30, regular, fade(fgDim, a), Paint.Align.CENTER);
        }

        private void bigRing(Canvas c, float used, int color, String name, String detail, float a) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(22);
            rect.set(110, 50, 290, 230);
            paint.setColor(fade(track, a));
            c.drawArc(rect, 0, 360, false, paint);
            paint.setColor(fade(color, a));
            c.drawArc(rect, -90, 360 * used, false, paint);
            paint.setStyle(Paint.Style.FILL);
            label(c, Math.round(used * 100) + "%", 200, 156, 44, medium, fade(fg, a), Paint.Align.CENTER);
            label(c, name, 200, 304, 34, medium, fade(fg, a), Paint.Align.CENTER);
            label(c, detail, 200, 346, 27, regular, fade(fgDim, a), Paint.Align.CENTER);
        }

        private void drawMoon(Canvas c, float a) {
            double age = Logic.moonAge(now.getTimeInMillis());
            float r = 88, bend = (float) Math.cos(age / 29.530588853 * 2 * Math.PI);
            boolean growing = age < 14.765;
            paint.setColor(fade(dark ? 0xFF3A3C48 : 0xFF6E7080, a));
            c.drawCircle(200, 150, r, paint);
            scratch.reset();
            rect.set(200 - r, 150 - r, 200 + r, 150 + r);
            scratch.arcTo(rect, -90, growing ? 180 : -180, true);
            // The terminator is half an ellipse; its width shrinks to nothing at the quarters.
            float half = Math.max(0.5f, Math.abs(bend) * r);
            rect.set(200 - half, 150 - r, 200 + half, 150 + r);
            scratch.arcTo(rect, 90, bend > 0 == growing ? -180 : 180, false);
            scratch.close();
            paint.setColor(fade(0xFFF4F1E4, a));
            c.drawPath(scratch, paint);
            label(c, Logic.moonName(age), 200, 310, 32, medium, fade(fg, a), Paint.Align.CENTER);
            label(c, "Day " + (int) (age + 1), 200, 350, 27, regular, fade(fgDim, a), Paint.Align.CENTER);
        }

        private void drawWorld(Canvas c, float a) {
            String[][] places = {{"London", "Europe/London"}, {"New York", "America/New_York"},
                    {"Tokyo", "Asia/Tokyo"}, {"Dubai", "Asia/Dubai"}};
            java.text.DateFormat f = DateFormat.getTimeFormat(getContext());
            for (int i = 0; i < places.length; i++) {
                f.setTimeZone(TimeZone.getTimeZone(places[i][1]));
                float y = 88 + i * 82;
                label(c, places[i][0], 40, y, 31, medium, fade(fg, a), Paint.Align.LEFT);
                label(c, f.format(now.getTime()), 360, y, 31, regular, fade(fgDim, a), Paint.Align.RIGHT);
            }
        }

        /** A hand with a thin stem and a thick rounded blade. */
        private void hand(Canvas c, float cx, float cy, double turn, float length, int color) {
            c.save();
            c.rotate((float) (turn * 360), cx, cy);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
            paint.setStrokeWidth(6.5f);
            c.drawLine(cx, cy, cx, cy - 34, paint);
            paint.setStrokeWidth(17);
            c.drawLine(cx, cy - 32, cx, cy - length, paint);
            c.restore();
        }

        /** The face of the desktop clock icon: sixty ticks that follow the rounded square, and four numerals. */
        private void drawClock(Canvas c, float cx, float cy, float a) {
            int strong = fade(dark ? 0xFFD8D8DC : 0xFF4D4D4D, a), faint = fade(dark ? 0xFF6E6E73 : 0xFFC4C4C4, a);
            int ink = fade(dark ? 0xFFFFFFFF : 0xFF0A0A0A, a);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 60; i++) {
                boolean hour = i % 5 == 0;
                double t = i / 60.0 * 2 * Math.PI;
                float x = (float) Math.sin(t), y = -(float) Math.cos(t), out = Logic.tick(t);
                float in = out - (i % 15 == 0 ? 36 : hour ? 61 : 26);
                paint.setColor(hour ? strong : faint);
                paint.setStrokeWidth(hour ? 6.3f : 5);
                c.drawLine(cx + x * in, cy + y * in, cx + x * out, cy + y * out, paint);
            }
            label(c, "12", cx, cy - 109 + 19, 53, medium, strong, Paint.Align.CENTER);
            label(c, "3", cx + 113, cy + 19, 53, medium, strong, Paint.Align.CENTER);
            label(c, "6", cx, cy + 108 + 19, 53, medium, strong, Paint.Align.CENTER);
            label(c, "9", cx - 115, cy + 19, 53, medium, strong, Paint.Align.CENTER);
            float m = now.get(Calendar.MINUTE), h = now.get(Calendar.HOUR) + m / 60f;
            hand(c, cx, cy, h / 12, 95, ink);
            hand(c, cx, cy, m / 60, 150, ink);
            paint.setColor(ink);
            c.drawCircle(cx, cy, 12.5f, paint);
        }

        /** Puts the moving second hand over the clock widget, wherever that is now. */
        private void placeHand() {
            if (hand == null) return;   // still being built
            int i = clockAt();
            if (i < 0 || getWidth() == 0) {
                hand.setVisibility(GONE);
                return;
            }
            float[] at = spot(i);
            float k = getWidth() / (float) W;
            int size = Math.round(at[2] * k);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hand.getLayoutParams();
            lp.width = lp.height = size;
            lp.leftMargin = Math.round(at[0] * k);
            lp.topMargin = Math.round(at[1] * k);
            hand.setLayoutParams(lp);
            hand.setVisibility(VISIBLE);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            post(this::placeHand);
        }

        private void drawCalendar(Canvas c, float x, float y, float size, float a) {
            Locale loc = Locale.getDefault();
            label(c, DateFormat.format("MMMM", now).toString().toUpperCase(loc), x + 40, y + 62, 27, bold,
                    fade(0xFFFF453A, a), Paint.Align.LEFT);
            Calendar first = (Calendar) now.clone();
            first.set(Calendar.DAY_OF_MONTH, 1);
            int start = (first.get(Calendar.DAY_OF_WEEK) - first.getFirstDayOfWeek() + 7) % 7;
            int days = now.getActualMaximum(Calendar.DAY_OF_MONTH), today = now.get(Calendar.DAY_OF_MONTH);
            float step = (size - 72) / 7f;
            String[] names = new java.text.DateFormatSymbols(loc).getShortWeekdays();
            for (int i = 0; i < 7; i++) {
                String n = names[(first.getFirstDayOfWeek() - 1 + i) % 7 + 1];
                label(c, n.isEmpty() ? "" : n.substring(0, 1), x + 36 + step * (i + 0.5f), y + 108, 22, medium,
                        fade(fgDim, a), Paint.Align.CENTER);
            }
            for (int d = 1; d <= days; d++) {
                int cell = start + d - 1;
                float px = x + 36 + step * (cell % 7 + 0.5f), py = y + 152 + (cell / 7) * 43;
                if (d == today) {
                    paint.setColor(fade(0xFFFF453A, a));
                    c.drawCircle(px, py - 8, 21, paint);
                }
                label(c, String.valueOf(d), px, py, 24, d == today ? medium : regular,
                        fade(d == today ? 0xFFFFFFFF : fg, a),
                        Paint.Align.CENTER);
            }
        }

        private void ring(Canvas c, float cx, float cy, float used, int color, String name, String detail, float a) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(15);
            rect.set(cx - 54, cy - 54, cx + 54, cy + 54);
            paint.setColor(fade(track, a));
            c.drawArc(rect, 0, 360, false, paint);
            paint.setColor(fade(color, a));
            c.drawArc(rect, -90, 360 * used, false, paint);
            paint.setStyle(Paint.Style.FILL);
            label(c, Math.round(used * 100) + "%", cx, cy + 11, 31, medium, fade(fg, a), Paint.Align.CENTER);
            label(c, name, cx + 88, cy - 6, 30, medium, fade(fg, a), Paint.Align.LEFT);
            label(c, detail, cx + 88, cy + 30, 24, regular, fade(fgDim, a), Paint.Align.LEFT);
        }

        private void drawSystem(Canvas c, float x, float y, float size, float a) {
            ring(c, x + 104, y + 118, memoryUsed, 0xFF30D158, "Memory", memory, a);
            ring(c, x + 104, y + 282, storageUsed, 0xFF0A84FF, "Storage", storage, a);
        }

        private String nameAt(int i) {
            Object slot = slots.get(Logic.clamp(i, 0, slots.size() - 1));
            return slot instanceof String ? (String) slot : nameOf(slot);
        }

        /** Draws an app's icon, or a shimmering placeholder until it is ready. True while either still animates. */
        private boolean drawIcon(Canvas c, App app, Bitmap fixed, float left, float top, float size, float a, long t) {
            Bitmap b = app == null ? fixed : app.icon;
            float in = 1;
            if (app != null && b != null) {
                if (app.shownAt == 0) app.shownAt = t;
                in = Math.min(1, (t - app.shownAt) / 280f);
            }
            if (b == null || in < 1) {
                scratch.reset();
                matrix.setScale(size / 100f, size / 100f);
                matrix.postTranslate(left, top);
                unit.transform(matrix, scratch);
                shimmer.setAlpha(Math.round(255 * a * (b == null ? 1 : 1 - in)));
                c.drawPath(scratch, shimmer);
            }
            if (b != null) {
                float pad = size * Icons.PAD / Icons.CORE;
                rect.set(left - pad, top - pad, left + size + pad, top + size + pad);
                icons.setAlpha(Math.round(255 * a * in));
                c.drawBitmap(b, null, rect, icons);
            }
            return b == null || in < 1;
        }

        /** The red number on the corner of an app's icon. */
        private void drawBadge(Canvas c, int n, float left, float top, float size, float a) {
            if (n == 0 || !badges) return;
            String s = n > 99 ? "99+" : String.valueOf(n);
            float r = Math.max(15, size * 0.16f), x = left + size - r * 0.62f, y = top + r * 0.62f;
            text.setTypeface(medium);
            text.setTextSize(r * 1.3f);
            float wide = Math.max(0, text.measureText(s) - r * 1.1f) / 2;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fade(0xFFFF383C, a));
            c.drawRoundRect(x - r - wide * 2, y - r, x + r, y + r, r, r, paint);
            label(c, s, x - wide, y + r * 0.46f, r * 1.3f, medium, fade(0xFFFFFFFF, a), Paint.Align.CENTER);
        }

        private void place(App app, float x, float y, float size) {
            app.x = x;
            app.y = y;
            app.size = size;
        }

        private float scaleAt(int i) {
            float d = i - dockPos;
            return 1 + mag * (float) Math.exp(-d * d / 1.7f);
        }

        /** The Dock runs along an edge: x and y below are worked out from the place along it and the distance to it. */
        private boolean drawDock(Canvas c, long t) {
            float away = Math.max(pad, hide), a = 1 - away;
            if (a <= 0) return false;
            boolean moving = false;
            int n = loaded ? items() : 13;
            int parts = loaded && restFrom > recentFrom ? 2 : 1;
            float s = Logic.dockScale(wish, n, mag, side, parts), split = 26 * s, gap = GAP * s, length = split * parts - gap;
            for (int i = 0; i < n; i++) length += ICON * s * scaleAt(i) + gap;
            float at = (side == BOTTOM ? W / 2f : 574) - length / 2, end = at + length, room = 22 * s, bar = BAR * s;
            float top = side == BOTTOM ? H - EDGE - bar : at - room, left = side == BOTTOM ? at - room
                    : side == LEFT ? EDGE : W - EDGE - bar;
            c.save();
            c.translate(side == LEFT ? -260 * away : side == RIGHT ? 260 * away : 0, side == BOTTOM ? 260 * away : 0);
            rect.set(left, top, side == BOTTOM ? end + room : left + bar, side == BOTTOM ? top + bar : end + room);
            glass(c, rect, 46 * s, a, dockTint);
            for (int i = 0; i < n; i++) {
                if (loaded && (i == restFrom || parts == 2 && i == recentFrom)) {
                    paint.setColor(fade(fgDim, a * 0.5f));
                    float mid = at + split / 2 - gap / 2, in = 24 * s;
                    if (side == BOTTOM) c.drawRect(mid - 1, top + in, mid + 1, top + bar - in, paint);
                    else c.drawRect(left + in, mid - 1, left + bar - in, mid + 1, paint);
                    at += split;
                }
                float size = ICON * s * scaleAt(i), up = EDGE + FOOT * s;
                if (loaded && slots.get(i) == bounce) {
                    float p = (t - bounceAt) / 700f;
                    if (p < 1) {
                        up += 46 * Math.abs((float) Math.sin(p * 2 * Math.PI)) * (1 - p);
                        moving = true;
                    } else bounce = null;
                }
                float x = side == BOTTOM ? at : side == LEFT ? up : W - up - size;
                float y = side == BOTTOM ? H - up - size : at, mid = at + size / 2;
                Object slot = loaded ? slots.get(i) : null;
                App app = slot instanceof App ? (App) slot : null;
                Bitmap fixed = slot == null ? null : slot.equals("Finder") ? findIcon : slot.equals("Apps") ? padIcon
                        : slot.equals("Inputs") ? inputIcon : gearIcon;
                if (mag == 0 && loaded && i == dockFocus) {   // without magnification a plate shows where the remote is
                    paint.setColor(fade(dark ? 0x4DFFFFFF : 0x99FFFFFF, a));
                    c.drawRoundRect(x - 7 * s, y - 7 * s, x + size + 7 * s, y + size + 7 * s, 28 * s, 28 * s, paint);
                }
                if (slot instanceof Folders.Folder) moving |= drawFolder(c, (Folders.Folder) slot, x, y, size, a, t);
                else moving |= drawIcon(c, app, fixed, x, y, size, a, t);
                if (i == dockFocus) focusMid = mid;
                if (app != null) {
                    place(app, x, y, size);
                    drawBadge(c, Notices.count(app.pkg), x, y, size, a);
                }
                if (dots && app != null && opened.contains(app.pkg)) {
                    paint.setColor(fade(fg, a));
                    float dot = EDGE + 8 * s;
                    c.drawCircle(side == BOTTOM ? mid : side == LEFT ? dot : W - dot, side == BOTTOM ? H - dot : mid,
                            3.5f, paint);
                }
                if (loaded && i == dockFocus) drawTip(c, nameAt(i), mid, EDGE + (FOOT + ICON * (1 + mag)) * s + 26, a);
                at += size + gap;
            }
            c.restore();
            return moving;
        }

        /** The name beside the focused icon, with a small arrow towards it. */
        private void drawTip(Canvas c, String s, float mid, float off, float a) {
            text.setTypeface(medium);
            text.setTextSize(28 * Look.text);
            float w = text.measureText(Text.t(s)) + 48;
            float x = side == BOTTOM ? Logic.clamp(Math.round(mid - w / 2), 20, Math.round(W - 20 - w))
                    : side == LEFT ? off : W - off - w, y = side == BOTTOM ? H - off - 52 : mid - 26;
            scratch.reset();
            if (side == BOTTOM) {
                scratch.moveTo(mid - 12, y + 51);
                scratch.lineTo(mid, y + 64);
                scratch.lineTo(mid + 12, y + 51);
            } else {
                float from = side == LEFT ? x + 1 : x + w - 1, to = side == LEFT ? x - 12 : x + w + 12;
                scratch.moveTo(from, mid - 12);
                scratch.lineTo(to, mid);
                scratch.lineTo(from, mid + 12);
            }
            scratch.close();
            paint.setColor(fade(tipTint, a));
            c.drawPath(scratch, paint);
            c.drawRoundRect(x, y, x + w, y + 52, 16, 16, paint);
            big = Look.text;
            label(c, s, x + w / 2, y + 36, 28, medium, fade(fg, a), Paint.Align.CENTER);
            big = 1;
        }

        /** A folder: a small pane of glass with up to nine of its apps in it. */
        private boolean drawFolder(Canvas c, Folders.Folder f, float left, float top, float size, float a, long t) {
            scratch.reset();
            matrix.setScale(size / 100f, size / 100f);
            matrix.postTranslate(left, top);
            unit.transform(matrix, scratch);
            paint.setColor(fade(Look.folder != 0 ? Look.folder & 0xFFFFFF | 0xB3000000 : dark ? 0x4DFFFFFF : 0x331C1C1E, a));
            c.drawPath(scratch, paint);
            boolean moving = false;
            List<App> apps = inside(f);
            float cell = size * 0.27f, small = size * 0.215f, from = size * 0.095f + (cell - small) / 2;
            for (int i = 0; i < Math.min(9, apps.size()); i++) {
                moving |= drawIcon(c, apps.get(i), null, left + from + i % 3 * cell, top + from + i / 3 * cell, small, a, t);
            }
            return moving;
        }

        private String nameOf(Object tile) {
            return tile instanceof App ? ((App) tile).label : ((Folders.Folder) tile).name;
        }

        private boolean drawPad(Canvas c, long t) {
            boolean moving = false;
            if (blur.getShader() != null) {
                blur.setAlpha(Math.round(255 * pad));
                c.drawRect(0, 0, W, H, blur);
            }
            paint.setColor(fade(padTint, pad));
            c.drawRect(0, 0, W, H, paint);
            rect.set(W / 2f - 230, 36, W / 2f + 230, 100);
            if (folder == null) {
                paint.setColor(fade(onSearch ? Look.accent : dark ? 0x33FFFFFF : 0x8CFFFFFF, pad));
                c.drawRoundRect(rect, 32, 32, paint);
                label(c, "Search", W / 2f, 78, 28, medium, fade(onSearch ? Look.ink : fgDim, pad), Paint.Align.CENTER);
            } else label(c, fit(folder.name, 40, bold, 1200), W / 2f, 84, 40, bold, fade(fg, pad), Paint.Align.CENTER);
            c.save();
            float zoom = 1.12f - 0.12f * pad;
            c.scale(zoom, zoom, W / 2f, H / 2f);
            c.clipRect(0, GRID_TOP - 24, W, H);
            float left = (W - COLS * CELL_W) / 2f;
            if (folder != null) {
                int rows = Math.min(ROWS, (tiles.size() + COLS - 1) / COLS);
                paint.setColor(fade(dark ? 0x24FFFFFF : 0x66FFFFFF, pad));
                c.drawRoundRect(left - 20, GRID_TOP - 22, W - left + 20, GRID_TOP + rows * CELL_H + 4, 56, 56, paint);
            }
            for (int i = 0; i < tiles.size(); i++) {
                float row = i / COLS - gridScroll;
                if (row < -1 || row > ROWS + 0.4f) continue;
                float seen = row < 0 ? Math.max(0, 1 + row * 1.5f) : 1;
                float x = left + (i % COLS) * CELL_W, y = GRID_TOP + row * CELL_H;
                boolean on = i == gridFocus && !onSearch;
                if (on) {
                    paint.setColor(fade(dark ? 0x3DFFFFFF : 0x8CFFFFFF, pad * seen));
                    c.drawRoundRect(x + 14, y - 4, x + CELL_W - 14, y + CELL_H - 16, 34, 34, paint);
                }
                float size = on ? 136 : 122;
                Object tile = tiles.get(i);
                float ix = x + (CELL_W - size) / 2, iy = y + 73 - size / 2;
                if (tile instanceof App) {
                    moving |= drawIcon(c, (App) tile, null, ix, iy, size, pad * seen, t);
                    place((App) tile, ix, iy, size);
                    drawBadge(c, Notices.count(((App) tile).pkg), ix, iy, size, pad * seen);
                } else {
                    moving |= drawFolder(c, (Folders.Folder) tile, ix, iy, size, pad * seen, t);
                    int sum = 0;
                    for (App in : inside((Folders.Folder) tile)) sum += Notices.count(in.pkg);
                    drawBadge(c, sum, ix, iy, size, pad * seen);
                }
                label(c, fit(nameOf(tile), 25, on ? medium : regular, CELL_W - 44), x + CELL_W / 2, y + 180, 25,
                        on ? medium : regular, fade(fg, pad * seen), Paint.Align.CENTER);
            }
            c.restore();
            return moving;
        }

        /** Shows a notification banner under the menu bar for a few seconds. */
        void notice(String title, String text) {
            noticeIcon = null;
            notice = new String[]{title, text};
            announceForAccessibility(Text.t(title) + ". " + Text.t(text));
            noticeAt = SystemClock.uptimeMillis();
            invalidate();
        }

        /** Slides in from the right edge and out again; tells whether it is moving. */
        private boolean drawNotice(Canvas c) {
            long age = SystemClock.uptimeMillis() - noticeAt;
            if (age >= 4500) {
                notice = null;
                return false;
            }
            float in = Math.min(1, Math.min(age / 260f, (4500 - age) / 260f)), ease = Look.still ? 1 : 1 - (1 - in) * (1 - in);
            float w = 560, x = W - 40 - w + (1 - ease) * (w + 60), y = 84;
            String first = fit(notice[1], 24, regular, w - 150), second = "", all = Text.t(notice[1]);
            if (!first.equals(all)) {   // two lines, broken between words
                int cut = all.lastIndexOf(' ', Math.max(0, text.breakText(all, true, w - 150, null)));
                if (cut > 0) {
                    first = all.substring(0, cut);
                    second = fit(all.substring(cut + 1), 24, regular, w - 150);
                }
            }
            rect.set(x, y, x + w, y + (second.isEmpty() ? 124 : 154));
            paint.setColor(dark ? 0xF02A2A2E : 0xF2F4F4F7);
            c.drawRoundRect(rect, 36, 36, paint);
            App from = noticeIcon;
            if (from != null && from.icon != null) drawIcon(c, from, null, x + 28, y + 28, 68, 1, SystemClock.uptimeMillis());
            Drawable icon = from != null && from.icon != null ? new android.graphics.drawable.ColorDrawable(0)
                    : getResources().getDrawable(R.drawable.icon, null);
            icon.setBounds((int) x + 26, (int) y + 26, (int) x + 98, (int) y + 98);
            icon.draw(c);
            label(c, fit(notice[0], 27, bold, w - 150), x + 120, y + 55, 27, bold, fg, Paint.Align.LEFT);
            label(c, first, x + 120, y + 91, 24, regular, fgDim, Paint.Align.LEFT);
            label(c, second, x + 120, y + 123, 24, regular, fgDim, Paint.Align.LEFT);
            if (in < 1) return true;
            postInvalidateDelayed(4250 - age);
            return false;
        }

        private void drawRowIcon(Canvas c, Object icon, float left, float top, float size, int ink) {
            if (icon instanceof App) drawIcon(c, (App) icon, null, left, top, size, popupIn, SystemClock.uptimeMillis());
            else if (icon instanceof Bitmap) {
                rect.set(left, top, left + size, top + size);
                icons.setAlpha(Math.round(255 * popupIn));
                c.drawBitmap((Bitmap) icon, null, rect, icons);
            } else if (icon != null) Glyphs.draw(c, (String) icon, left, top, size, ink);
        }

        /** Fast at first, a little too far, then back: how panels open. */
        private float spring(float x) {
            float d = x - 1;
            return 1 + 2.1f * d * d * d + 1.1f * d * d;
        }

        /** Tells whether the panel is still changing its size. */
        private boolean drawPopup(Canvas c, Popup p, float k) {
            paint.setColor(fade(0x73000000, popupIn));
            c.drawRect(0, 0, W, H, paint);
            int rows = Math.min(9, p.labels.size()), first = Logic.clamp(p.focus - rows / 2, 0, p.labels.size() - rows);
            float row = 72, w = p.hasIcons() ? 690 : 620, h = 104 + rows * row + 20;
            boolean opening = popup != null;
            if (popupH == 0) {
                popupW = w;
                popupH = h;
            }
            popupW = Math.abs(w - popupW) < 1 ? w : ease(popupW, w, k);   // one panel turns into the next
            popupH = Math.abs(h - popupH) < 1 ? h : ease(popupH, h, k);
            c.save();
            float s = opening ? spring(popupIn) : 1, z = opening ? 0.8f + 0.2f * s : 0.95f + 0.05f * popupIn;
            c.translate((fromX - W / 2f) * (1 - s) * 0.3f, (fromY - H / 2f) * (1 - s) * 0.3f);
            c.scale(z, z, W / 2f, H / 2f);
            float x = (W - w) / 2, y = (H - h) / 2;
            rect.set((W - popupW) / 2, (H - popupH) / 2, (W + popupW) / 2, (H + popupH) / 2);
            glass(c, rect, 36, popupIn, popupTint);
            rect.set((W - popupW) / 2, (H - popupH) / 2, (W + popupW) / 2, (H + popupH) / 2);
            c.clipRect(rect);
            label(c, fit(p.title, 32, medium, w - 80), W / 2f, y + 64, 32, bold, fade(fg, popupIn),
                    Paint.Align.CENTER);
            for (int i = first; i < first + rows; i++) {
                float ry = y + 104 + (i - first) * row;
                if (i == p.focus) {
                    paint.setColor(fade(Look.accent, popupIn));
                    c.drawRoundRect(x + 18, ry, x + w - 18, ry + row - 6, 20, 20, paint);
                }
                char mark = p.marks.charAt(i);
                int ink = fade(i == p.focus ? Look.ink : mark == '!' ? 0xFFFF453A : fg, popupIn);
                float left = p.marks.indexOf("\u2713") >= 0 ? 74 : 46;   // ticks stand before the names, in their own column
                if (p.hasIcons()) {
                    left -= left > 46 ? 0 : 8;
                    drawRowIcon(c, p.icons.get(i), x + left, ry + 10, 46, ink);
                    left += 64;
                }
                label(c, fit(p.labels.get(i), 29, regular, w - left - 70), x + left, ry + 43, 29, regular, ink,
                        Paint.Align.LEFT);
                if (mark == '\u2713') label(c, "\u2713", x + 38, ry + 43, 27, medium, ink, Paint.Align.LEFT);
                if (mark == '\u203a') label(c, "\u203a", x + w - 40, ry + 43, 34, regular, ink, Paint.Align.RIGHT);
            }
            c.restore();
            return popupW != w || popupH != h;
        }

        // ---- menu bar ----------------------------------------------------------------------------------------

        private static final int MENUS = 4;
        private static final String[] SIGNS = {"Notifications", "Control Center", "Wi-Fi", "Date and time"};

        /** The menus on the left; after them the signs on the right, which open a window or a page instead. */
        private void openBar() {
            if (Kids.on(prefs)) return;
            closePad();
            Popup own = new Popup("GlassDock"), view = new Popup("View"), go = new Popup("Go"), app;
            own.add("About this TV", () -> openTile("About this TV"));
            own.line();
            own.add("Settings", this::showSettings);
            own.add("TV settings", () -> open(new Intent(Settings.ACTION_SETTINGS)));
            own.line();
            own.add("Recent apps", () -> openTile("Recent apps"));
            own.add("Close apps", this::showOpen);
            own.line();
            own.add("Screen saver", () -> openTile("Screen saver"));
            own.add("Sleep", () -> {
                if (!HomeService.sleepNow()) openTile("No helper");
            });
            own.add("Lock Screen", this::lock);
            app = menuOf(slots.get(dockFocus));
            if (app == null) {
                app = new Popup(nameAt(dockFocus));
                app.add("Open", this::click);
            }
            view.add("Appearance", () -> showLooks(-1));
            view.line();
            view.add("Mission Control", () -> openTile("Mission Control"));
            view.add("Wallpaper", () -> showWallpapers(0));
            view.add("Widget gallery", this::showGallery);
            view.add("Desktops", () -> showSpaces(-1));
            view.add("Desktop & Dock", () -> showDesk(0));
            go.add("Finder", () -> openTile("Finder"));
            go.add("Send from phone", () -> openTile("Send from phone"));
            go.add("All apps", () -> padOpen = true);
            go.add("Search", this::askSearch);
            go.add("Inputs", this::showInputs);
            go.line();
            for (App a : all) if (a.pkg.equals("com.android.vending")) go.add("Play Store", () -> launch(a));
            List<Shortcut> quick = shortcuts();
            if (!quick.isEmpty()) go.line();
            for (int i = 0; i < Math.min(5, quick.size()); i++) {
                Shortcut run = quick.get(i);
                go.add(run.name, () -> run(run));
                go.icon("Shortcuts");
            }
            bar = new ArrayList<>(Arrays.asList(own, app, view, go));
            for (String sign : SIGNS) bar.add(new Popup(sign));
            barAt = barRow = 0;
            invalidate();
        }

        private void closeBar() {
            barAt = -1;
            invalidate();
        }

        private void moveBar(int dx, int dy) {
            if (dx != 0) {
                barAt = Logic.clamp(barAt + dx, 0, bar.size() - 1);
                barRow = 0;
            } else if (barAt >= MENUS ? dy > 0 : barRow + dy < 0) closeBar();
            else if (barAt < MENUS) barRow = Math.min(bar.get(barAt).labels.size() - 1, barRow + dy);
        }

        private void clickBar() {
            Popup menu = bar.get(barAt);
            int row = barRow;
            boolean sign = barAt >= MENUS;
            closeBar();
            if (!sign) menu.actions.get(row).run();
            else if (menu.title.equals("Date and time")) openTile("Notifications");   // the clock opens Notification Center, as on the Mac
            else openTile(menu.title);
        }

        /** The open menu, hanging from its name. */
        private void drawMenu(Canvas c) {
            if (barAt < 0 || barAt >= MENUS) return;
            Popup p = bar.get(barAt);
            float row = 58, w = 300, h = 24;
            text.setTypeface(regular);
            text.setTextSize(27 * big);
            for (String s : p.labels) w = Math.max(w, text.measureText(Text.t(s)) + 128);
            h += p.labels.size() * row + p.lines.size() * 18;
            float x = barX[barAt], y = 66;
            c.save();
            float z = 0.92f + 0.08f * barIn;
            c.scale(z, z, x, y);
            rect.set(x, y, x + w, y + h);
            glass(c, rect, 26, barIn, dark ? 0xCC1C1D24 : 0xD9F7F7FA);
            float ry = y + 12;
            for (int i = 0; i < p.labels.size(); i++) {
                if (p.lines.contains(i)) {
                    paint.setColor(fade(track, barIn));
                    c.drawRect(x + 24, ry + 8, x + w - 24, ry + 10, paint);
                    ry += 18;
                }
                boolean on = i == barRow;
                if (on) {
                    paint.setColor(fade(Look.accent, barIn));
                    c.drawRoundRect(x + 12, ry, x + w - 12, ry + row, 16, 16, paint);
                }
                int ink = fade(on ? Look.ink : p.marks.charAt(i) == '!' ? 0xFFFF453A : fg, barIn);
                if (p.icons.get(i) instanceof String) Glyphs.symbol(c, (String) p.icons.get(i), x + 30, ry + 13, 32, ink);
                label(c, p.labels.get(i), x + 80, ry + 38, 27, regular, ink, Paint.Align.LEFT);
                ry += row;
            }
            c.restore();
        }

        /** Marks the name or sign the remote is on. */
        private void pill(Canvas c, int i, float a) {
            if (i != barAt) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(fade((barInk & 0xFFFFFF) | 0x3D000000, a * barIn));
            c.drawRoundRect(barX[i], 8, barX[i] + barW[i], 56, 16, 16, paint);
        }

        // ---- remote ------------------------------------------------------------------------------------------

        private boolean isOk(int code) {
            return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            boolean hidden = tucked, rested = e.getEventTime() - lastKey > 350;
            lastKey = e.getEventTime();
            if (locked) return keyLocked(code, e) || super.onKeyDown(code, e);
            moved = true;
            wake();
            if (isOk(code)) {
                if (e.getRepeatCount() == 0) held = hidden;   // the first press only brings the Dock back
                else if (!held && e.isLongPress()) {
                    held = true;
                    showOptions();
                }
                return true;
            }
            int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
            if (dx == 0 && dy == 0) {
                if (code == KeyEvent.KEYCODE_SEARCH) {
                    askSearch();
                    return true;
                }
                String key = Logic.colour(code);
                if (key != null) {
                    pressOrHold(key, key + "_hold", e);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && !does("key_play").isEmpty()) {
                    if (e.getRepeatCount() == 0) press("key_play");
                    return true;
                }
                boolean next = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP;
                if (next || code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN) {
                    if (e.getRepeatCount() == 0 && popup == null && !padOpen && barAt < 0) goSpace(next ? 1 : -1, false);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MENU) {
                    showOptions();
                    return true;
                }
                // Back closes what is open and otherwise does nothing: this is the home screen.
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    if (e.getRepeatCount() > 0) return true;
                    pressOrHold(null, "key_back", e);
                    if (barAt >= 0) closeBar();
                    else if (drop != null) drop = null;
                    else if (grabbed) grabbed = false;
                    else if (popup != null && popup.page && inSide) dismiss();
                    else if (popup != null && popup.back != null) popup.back.run();
                    else if (popup != null) dismiss();
                    else if (padOpen && folder != null) openFolder(null);
                    else closePad();
                    invalidate();
                    return true;
                }
                return super.onKeyDown(code, e);
            }
            if (!loaded) return true;
            if (barAt >= 0) {
                moveBar(dx, dy);
                if (speak()) Sounds.tick();
                invalidate();
                return true;
            }
            if (popup == null && !padOpen && side != BOTTOM) {   // turn the keys with the Dock: towards the centre is up
                int along = dy;
                dy = side == LEFT ? -dx : dx;
                dx = along;
            }
            if (popup != null && popup.page) moveWindow(dx, dy);
            else if (popup != null) {
                popup.focus = Math.max(0, Math.min(popup.labels.size() - 1, popup.focus + dy));
            } else if (padOpen) {
                int next = Logic.grid(gridFocus, dx, dy, COLS, tiles.size());
                if (onSearch) {
                    if (dy > 0 && !tiles.isEmpty()) onSearch = false;
                    else if (dy < 0 && e.getRepeatCount() == 0) openBar();
                } else if (next < 0 && folder != null) openFolder(null);
                else if (next < 0) onSearch = true;
                else gridFocus = next;
            } else if (dy < 0) {
                if (e.getRepeatCount() == 0) padOpen = true;
            } else if (dy > 0) {
                if (e.getRepeatCount() == 0) askSearch();
            } else if (!hidden) {
                // At the end of the Dock one more press, after a short pause, leads to the next desktop.
                if (e.getRepeatCount() == 0 && rested && (dockFocus + dx < 0 || dockFocus + dx >= items())) goSpace(dx, false);
                dockFocus = Math.max(0, Math.min(items() - 1, dockFocus + dx));
            }
            if (speak()) Sounds.tick();
            invalidate();
            return true;
        }

        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
            String wait = waiting;
            letGo();
            if (wait != null && !e.isCanceled()) press(wait);
            if (locked) {
                boolean open = isOk(code) || !pinned() && code == KeyEvent.KEYCODE_BACK;
                if (open && !held) unlock();
                held = false;
                return open || super.onKeyUp(code, e);
            }
            if (!isOk(code)) return super.onKeyUp(code, e);
            if (!held && !e.isCanceled() && loaded) {
                Sounds.pop();
                click();
            }
            held = false;
            speak();
            return true;
        }

        private void dismiss() {
            if (popup == null) return;
            fading = popup;
            popup = null;
            drop = null;
            grabbed = false;
            removeCallbacks(peek);
            invalidate();
        }

        private void show(Popup p) {
            if (popup == null) {   // it grows from the Dock's icon, or from the middle
                fromX = !padOpen && side == BOTTOM && focusMid > 0 ? focusMid : W / 2f;
                fromY = padOpen ? H / 2f : side == BOTTOM ? H : H / 2f;
                popupH = 0;
                if (p.page) fromX = side == BOTTOM ? W * 0.7f : W / 2f;
                inSide = p.page && wantSide;
                if (p.page) placeSide();
            }
            if (p.page) arrive(p);
            wantSide = false;
            drop = null;
            barAt = -1;
            popup = p;
            invalidate();
        }

        private void closePad() {
            padOpen = false;
            onSearch = false;
            if (folder != null) openFolder(null);
        }

        /** Search over apps, settings, sums and, last, the Play Store. */
        private void askSearch() {
            if (loaded && !locked && !Spotlight.isOpen()) new Spotlight(getContext(), dark, frosted, this::hits).show();
        }

        private List<Spotlight.Hit> hits(String text) {
            List<Spotlight.Hit> out = new ArrayList<>();
            String sum = Logic.sum(text);
            if (sum != null) out.add(new Spotlight.Hit(sum, "Calculator", Glyphs.tile("Calculator"), null));
            for (int rank = 0; rank < 3; rank++) {
                for (App a : all) {
                    if (Logic.rank(a.label, text) == rank) {
                        out.add(new Spotlight.Hit(a.label, "App", a.icon, () -> launch(a)));
                    }
                }
                if (Kids.on(prefs)) continue;
                for (Shortcut s : shortcuts()) {
                    if (Logic.rank(s.name, text) == rank) out.add(new Spotlight.Hit(s.name, "Shortcut", Glyphs.tile("Shortcuts"), () -> run(s)));
                }
                addSettings(out, text, rank);
            }
            // The store stays in sight however many apps fit.
            while (out.size() >= Spotlight.ROWS) out.remove(out.size() - 1);
            if (sum == null && !Kids.on(prefs)) {
                out.add(new Spotlight.Hit(text, "Search in Play Store", storeIcon(), () -> open(new Intent(
                        Intent.ACTION_VIEW, Uri.parse("market://search?c=apps&q=" + Uri.encode(text))))));
            }
            return out;
        }

        private Bitmap storeIcon() {
            for (App a : all) if (a.pkg.equals("com.android.vending")) return a.icon;
            return gearIcon;
        }

        /** The entries of Settings and System, found by their name in English or in the chosen language. */
        private void addSettings(List<Spotlight.Hit> out, String text, int rank) {
            for (java.util.Map.Entry<String, Runnable> e : places().entrySet()) {
                String name = e.getKey(), shown = Text.t(name);
                int en = Logic.rank(name, text), own = Logic.rank(shown, text);
                if (rank != (en < 0 ? own : own < 0 ? en : Math.min(en, own))) continue;
                out.add(new Spotlight.Hit(shown, "Settings", Glyphs.tile(name), () -> {
                    e.getValue().run();
                    inSide = false;
                    invalidate();
                }));
            }
        }

        // ---- screen readers ----------------------------------------------------------------------------------

        /** What a screen reader should say about the place the remote has moved to. */
        private String describe() {
            if (!loaded) return "GlassDock";
            if (locked) return Text.t(onForgot ? "Forgot the PIN?" : "Press OK to open");
            if (barAt >= 0) {
                Popup menu = bar.get(barAt);
                return Text.t(menu.title) + (barAt >= MENUS ? "" : ". " + Text.t(menu.labels.get(barRow)) + ", "
                        + Text.t(barRow + 1 + " of " + menu.labels.size()));
            }
            if (popup != null && popup.page) return describeWindow();
            if (popup != null) {
                char mark = popup.marks.charAt(popup.focus);
                return Text.t(popup.title) + ". " + Text.t(popup.labels.get(popup.focus))
                        + (mark == '\u2713' ? ", " + Text.t("selected") : "") + ", "
                        + Text.t(popup.focus + 1 + " of " + popup.labels.size());
            }
            if (padOpen) {
                return onSearch ? Text.t("Search") : tiles.isEmpty() ? "" :
                        nameOf(tiles.get(gridFocus)) + ", " + Text.t(gridFocus + 1 + " of " + tiles.size());
            }
            return Text.t(nameAt(dockFocus)) + ", " + Text.t(dockFocus + 1 + " of " + items());
        }

        /** Tells whether there was anything new to say. */
        private boolean speak() {
            String now = describe();
            if (now.equals(spoken)) return false;
            spoken = now;
            setContentDescription(now);
            announceForAccessibility(now);
            return true;
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setContentDescription(describe());
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
        }

        @Override
        public boolean performAccessibilityAction(int action, Bundle arguments) {
            boolean press = action == AccessibilityNodeInfo.ACTION_CLICK;
            if (!press && action != AccessibilityNodeInfo.ACTION_LONG_CLICK || !loaded) {
                return super.performAccessibilityAction(action, arguments);
            }
            if (locked) unlock();
            else if (press) click();
            else showOptions();
            speak();
            return true;
        }

        private void click() {
            if (barAt >= 0) {
                clickBar();
                return;
            }
            if (popup != null && popup.page) clickWindow();
            else if (popup != null) {
                Runnable r = popup.actions.get(popup.focus);
                if (!popup.stays) dismiss();
                r.run();
            } else if (padOpen) {
                if (onSearch) askSearch();
                else if (!tiles.isEmpty()) {
                    Object tile = tiles.get(gridFocus);
                    if (tile instanceof App) launch((App) tile);
                    else openFolder((Folders.Folder) tile);
                }
            } else {
                Object slot = slots.get(dockFocus);
                bounce = bounces && !Look.still ? slot : null;
                bounceAt = SystemClock.uptimeMillis();
                if (slot instanceof App) launch((App) slot);
                else if (slot instanceof Folders.Folder) openDockFolder((Folders.Folder) slot);
                else if (slot.equals("Apps")) padOpen = true;
                else if (slot.equals("Inputs")) showInputs();
                else openTile((String) slot);
            }
            invalidate();
        }

        /** The app's window grows out of its icon. */
        private Bundle grow(App app) {
            if (Look.still) return null;
            float k = getWidth() / (float) W, size = app.size > 0 ? app.size : 160;
            float x = app.size > 0 ? app.x : (W - size) / 2, y = app.size > 0 ? app.y : (H - size) / 2;
            return android.app.ActivityOptions.makeScaleUpAnimation(this, Math.round(x * k), Math.round(y * k),
                    Math.round(size * k), Math.round(size * k)).toBundle();
        }

        private void launch(App app) {
            if (Kids.on(prefs) && Kids.left(prefs) == 0) {
                notice("Time is up", "Ask a grown-up for more time.");
                return;
            }
            unlocked(app.pkg, app.label, () -> {
                if (!open(new Intent(Intent.ACTION_MAIN).setComponent(app.component), grow(app))) return;
                opened.remove(app.pkg);   // so that it moves to the end
                opened.add(app.pkg);
                arrangeDock();
            });
        }

        /** Goes on at once, or after the PIN when the app is locked. */
        private void unlocked(String pkg, String name, Runnable then) {
            if (Lock.isLocked(prefs, pkg)) askPin(name, then);
            else then.run();
        }

        private void askPin(String title, Runnable then) {
            pinPad(title, "Enter the PIN", pin -> {
                if (Lock.check(prefs, pin)) {
                    post(then);   // after the pad has closed
                    return null;
                }
                int wait = Lock.waitSeconds();
                return wait > 0 ? "Try again in " + wait + " seconds" : "Wrong PIN";
            });
        }

        private void pinPad(String title, String message, java.util.function.Function<String, String> check) {
            dismiss();
            new PinPad(getContext(), dark, () -> frosted, title, message, check).show();
        }

        private void newPin(String title, Runnable then) {
            String[] first = {null};
            pinPad(title, "Choose four digits", pin -> {
                if (first[0] == null) {
                    first[0] = pin;
                    return "Enter them once more";
                }
                if (!first[0].equals(pin)) {
                    first[0] = null;
                    return "Not the same. Choose four digits";
                }
                Lock.setPin(prefs, pin);
                post(then);
                return null;
            });
        }

        /** Without a PIN it offers to set one; with one, whoever wants to change anything must know it. */
        private void openLock() {
            if (Lock.hasPin(prefs)) askPin("App lock", () -> showLock(0));
            else newPin("App lock", () -> showLock(0));
        }

        private void showLock(int focus) {
            section = "Privacy & Security";
            Popup p = panel("App lock", focus, to(section, "App lock"));
            for (int i = 0; i < all.size(); i++) {
                App a = all.get(i);
                int at = i;
                p.add(a.label, () -> {
                    Lock.toggle(prefs, a.pkg);
                    showLock(at);
                }, Lock.isLocked(prefs, a.pkg) ? '1' : '0');
                p.icon(a);
            }
            p.group(null);
            p.add("Change PIN", () -> newPin("App lock", () -> showLock(0)));
            p.add("Turn off app lock", () -> {
                prefs.edit().remove("pin").remove("locked").apply();
                dismiss();
                notice("App lock is off", "All apps open without a PIN.");
            }, '!');
            show(p);
        }

        private void askFolder(App app, Folders.Folder rename) {
            dismiss();
            new MacAlert(getContext(), dark, rename == null ? "New folder" : rename.name, "Give the folder a name.")
                    .icon("Folder").askText("Movies, News, Games\u2026", "Done", name -> {
                String s = name.trim();
                if (s.isEmpty()) notice("Nothing changed", "The folder needs a name.");
                else if (rename != null) {
                    List<String> docked = dockFolders();
                    docked.replaceAll(n -> n.equals(rename.name) ? s : n);
                    rename.name = s;
                    saveDockFolders(docked);
                    saveFolders();
                } else into(app, new Folders.Folder(s));
            });
        }

        private void into(App app, Folders.Folder f) {
            Folders.put(folders, app.pkg, f);
            saveFolders();
            if (f != null && folder == null) gridFocus = Math.max(0, tiles.indexOf(f));
        }

        private void showFolders(App app, Runnable back) {
            Popup p = panel("Move to folder", 0, back);
            p.page = false;
            Folders.Folder in = Folders.of(folders, app.pkg);
            for (Folders.Folder f : folders) {
                p.add(f.name, () -> {
                    dismiss();
                    into(app, f);
                }, f == in ? '\u2713' : ' ');
                p.icon("Move to folder");
            }
            p.add("New folder", () -> askFolder(app, null));
            show(p);
        }

        private Popup folderOptions(Folders.Folder f, boolean inDock) {
            Popup p = new Popup(f.name);
            p.add("Open", () -> {
                if (inDock) openDockFolder(f);
                else openFolder(f);
            });
            p.add(dockFolders().contains(f.name) ? "Remove from Dock" : "Add to Dock", () -> {
                if (!dockFolder(f)) notice("No room left", "The Dock holds " + DOCK_FOLDERS + " folders. Remove one first.");
            });
            p.add("Rename", () -> askFolder(null, f));
            p.add("Ungroup", () -> {
                folders.remove(f);
                saveFolders();
            });
            return p;
        }

        /** The apps of a folder on a pane beside its icon in the Dock. */
        private void openDockFolder(Folders.Folder f) {
            List<App> apps = inside(f);
            if (apps.isEmpty()) return;
            float w = DockFolder.wide(apps.size()), h = DockFolder.tall(apps.size()), off = EDGE + BAR + 34;
            float x = side == LEFT ? off : side == RIGHT ? W - off - w : Math.max(20, Math.min(W - 20 - w, focusMid - w / 2));
            float y = side == BOTTOM ? H - off - h : Math.max(76, Math.min(H - 20 - h, focusMid - h / 2));
            new DockFolder(getContext(), dark, () -> frosted, f.name, apps, x, y, this::launch).show();
        }

        /** The menu of something in the Dock, or null for a place without one. */
        private Popup menuOf(Object slot) {
            if (slot instanceof App) return options((App) slot, true);
            if (slot instanceof Folders.Folder) return folderOptions((Folders.Folder) slot, true);
            if (!slot.equals("Finder")) return null;
            Popup p = new Popup("Finder");
            p.add("Open", () -> openTile("Finder"));
            p.add("Remove from Dock", () -> {
                prefs.edit().putInt("dock_finder", 0).apply();
                applyDock();
                notice("Finder", "It is still in the Go menu and in Control Center.");
            });
            return p;
        }

        private void showOptions() {
            if (popup != null || barAt >= 0 || !loaded || locked || Kids.on(prefs)) return;
            if (!padOpen) {
                Popup p = menuOf(slots.get(dockFocus));
                if (p == null) openTile("Control Center");
                else show(p);
            } else if (!onSearch && !tiles.isEmpty()) {
                Object tile = tiles.get(gridFocus);
                show(tile instanceof App ? options((App) tile, false) : folderOptions((Folders.Folder) tile, false));
            }
        }

        private Popup options(App app, boolean inDock) {
            int at = indexInDock(app);
            Popup p = new Popup(app.label);
            p.add("Open", () -> launch(app));
            if (inDock && at > 0) p.add(side == BOTTOM ? "Move left" : "Move up", () -> move(at, -1));
            if (inDock && at >= 0 && at < dock.size() - 1) p.add(side == BOTTOM ? "Move right" : "Move down", () -> move(at, 1));
            if (at >= 0) p.add("Remove from Dock", () -> {
                dock.remove(at);
                saveDock(dock);
                arrangeDock();
            });
            else if (dock.size() < MAX_DOCK) p.add("Add to Dock", () -> {
                dock.add(app);
                saveDock(dock);
                arrangeDock();
            });
            if (!inDock) p.add("Move to folder", () -> showFolders(app, this::showOptionsAgain), '\u203a');
            if (!inDock && Folders.of(folders, app.pkg) != null) p.add("Take out of folder", () -> into(app, null));
            p.add("App info", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", app.pkg, null))));
            Intent page = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + app.pkg));
            if (page.resolveActivity(getPackageManager()) != null) p.add("Show in Play Store", () -> open(page));
            // Android itself asks before anything is removed. Apps that are part of the TV can only be disabled in App info.
            if (removable(app.pkg)) p.add("Uninstall", () -> open(new Intent(Intent.ACTION_DELETE,
                    Uri.fromParts("package", app.pkg, null))), '!');
            return p;
        }

        private void showOptionsAgain() {
            popup = null;
            showOptions();
        }

        private boolean removable(String pkg) {
            try {
                return (getPackageManager().getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_SYSTEM) == 0;
            } catch (PackageManager.NameNotFoundException e) {
                return false;
            }
        }

        private int indexInDock(App app) {
            for (int i = 0; i < dock.size(); i++) if (dock.get(i).pkg.equals(app.pkg)) return i;
            return -1;
        }

        private void move(int at, int by) {
            Collections.swap(dock, at, at + by);
            saveDock(dock);
            arrangeDock();
        }

        private void showSettings() {
            if (Kids.on(prefs)) {
                askPin("Kids mode", () -> showKids(0));
                return;
            }
            wantSide = true;
            visit(section);
        }

        // The sidebar, in the order of the Mac; null leaves a gap.
        private final String[] SIDE = {"Wi-Fi", "Bluetooth", "General", "Accessibility", "Appearance", "Desktop & Dock",
                "Displays", "Menu Bar", "Wallpaper", "Notifications", "Sound", "Focus", "Screen Time", "Kids mode",
                "Lock Screen", "Privacy & Security", "Shortcuts", "Remote & Keyboard"};
        private final List<String> GAPS = Arrays.asList("General", "Notifications", "Lock Screen");

        /** Opens the page of one entry of the sidebar. */
        private void visit(String name) {
            switch (name) {
                case "Wi-Fi": {
                    Popup p = page(name, 0);
                    p.about = "Choose the network this TV uses.";
                    p.add("Network", () -> leave(new Intent(Settings.ACTION_WIFI_SETTINGS)), '\u203a');
                    p.value(host.network());
                    show(p);
                    break;
                }
                case "Bluetooth": {
                    Popup p = page(name, 0);
                    p.about = "Connect remotes, speakers, headphones and keyboards.";
                    p.add("Devices", () -> openTile("Bluetooth"), '\u203a');
                    show(p);
                    break;
                }
                case "General": showGeneral(); break;
                case "Accessibility": {
                    Popup p = page(name, 0);
                    p.about = "Make GlassDock easier to see, and turn on its helper.";
                    p.add("GlassDock helper", () -> leave(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)), '\u203a');
                    p.value(HomeService.connected ? "On" : "Off");
                    p.group("Motion");
                    flip(p, "Reduce motion", "still", 0, this::relook);
                    p.group("Display");
                    flip(p, "Increase contrast", "contrast", 0, this::relook);
                    flip(p, "Reduce transparency", "solid", 0, this::relook);
                    p.group("Text");
                    choice(p, "Text size", "text_size", 0, new String[]{"Default", "Large", "Larger"}, this::relook, null);
                    p.group(null);
                    tv(p, "Accessibility settings", "Accessibility");
                    show(p);
                    break;
                }
                case "Appearance": showLooks(-1); break;
                case "Desktop & Dock": showDesk(0); break;
                case "Displays": {
                    Popup p = page(name, 0);
                    tv(p, "Picture", "Picture");
                    p.add("Night Shift", () -> showShift(-1), '\u203a');
                    p.value(Plan.SHIFT.on(getContext()) ? "On" : "Off");
                    show(p);
                    break;
                }
                case "Menu Bar": {
                    Popup p = page(name, 0);
                    p.add("Control Center", () -> openTile("Control Center"), '\u203a');
                    p.add("Edit controls", () -> openTile("Edit controls"), '\u203a');
                    p.add("Spotlight", this::askSearch, '\u203a');
                    tv(p, "Date and time", "Date and time");
                    show(p);
                    break;
                }
                case "Wallpaper": showWallpapers(0); break;
                case "Notifications": showNotices(); break;
                case "Sound": showSound(); break;
                case "Focus": showFocus(0); break;
                case "Lock Screen": showLockScreen(0); break;
                case "Screen Time": showScreenTime(0); break;
                case "Kids mode": {   // what lies behind it needs the PIN
                    Popup p = page(name, 0);
                    p.about = "Only the apps you allow, for as long as you allow.";
                    p.add(Lock.hasPin(prefs) ? "Enter the PIN" : "Choose a PIN", this::openKids, '\u203a');
                    p.icon("App lock");
                    show(p);
                    break;
                }
                case "Privacy & Security": {
                    Popup p = page(name, 0);
                    p.add("App lock", this::openLock, '\u203a');
                    p.value(Lock.hasPin(prefs) ? "On" : "Off");
                    p.group(null);
                    tv(p, "Accounts", "Accounts");
                    tv(p, "Security", "Security");
                    show(p);
                    break;
                }
                case "Shortcuts": showShortcuts(0); break;
                case "Remote & Keyboard": {
                    Popup p = page(name, 0);
                    p.add("Remote shortcuts", () -> showKeys(0), '\u203a');
                    tv(p, "Keyboard", "Keyboard");
                    show(p);
                    break;
                }
            }
        }

        /** The first page of a section. Back leads from it to the sidebar. */
        private Popup page(String name, int focus) {
            section = name;
            Popup p = panel(name, focus, () -> {
                if (!inSide) inSide = true;
                else dismiss();
            });
            p.section = name;
            return p;
        }

        /** Back to a section, with the entry chosen again that led away from it. */
        private Runnable to(String name, String entry) {
            return () -> {
                visit(name);
                if (popup != null) popup.focus = Math.max(0, popup.labels.indexOf(entry));
            };
        }

        /** All that search can find in Settings, by name. */
        private java.util.Map<String, Runnable> places() {
            java.util.Map<String, Runnable> all = new java.util.LinkedHashMap<>();
            for (String name : SIDE) all.put(name, () -> visit(name));
            for (String name : new String[]{"Dock position on screen", "Magnification", "Folders in the Dock", "Finder in the Dock",
                    "Recent apps in the Dock", "Animate opening apps", "Desktops", "Widget gallery", "Weather", "Photos",
                    "Widget size", "Placement", "Clock style"}) all.put(name, to("Desktop & Dock", name));
            for (String name : new String[]{"Language", "Backup", "Sleep timer", "Apps", "TV settings"}) all.put(name, to("General", name));
            all.put("Liquid Glass", () -> showLooks(GLASS_AT));
            all.put("Accent colour", () -> showLooks(ACCENT_AT));
            all.put("Icon style", () -> showLooks(STYLE_AT));
            all.put("Folder colour", () -> showLooks(FOLDER_AT));
            for (String name : new String[]{"Reduce motion", "Increase contrast", "Reduce transparency", "Text size"}) {
                all.put(name, to("Accessibility", name));
            }
            all.put("Add Focus\u2026", this::showNewFocus);
            all.put("Lock now", this::lock);
            all.put("Notification Center widgets", this::showNoticeWidgets);
            all.put("Night Shift", () -> showShift(-1));
            all.put("Screen saver", () -> showSaver(0));
            all.put("App lock", to("Privacy & Security", "App lock"));
            all.put("Remote shortcuts", () -> showKeys(0));
            all.put("Interface sounds", to("Sound", "Interface sounds"));
            all.put("Close apps", this::showOpen);
            for (String name : new String[]{"Recent apps", "Control Center", "Edit controls", "About this TV", "Mission Control",
                    "Finder", "Send from phone"}) all.put(name, () -> openTile(name));
            for (String[] page : TV_PAGES) {
                Intent i = tvPage(page[0]);
                if (i != null && !all.containsKey(page[0])) all.put(page[0], () -> leave(i));
            }
            return all;
        }

        // The TV's own pages. TVs differ, so only those that this one has are listed.
        private final String[][] TV_PAGES = {{"All apps", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS},
                {"Picture", Settings.ACTION_DISPLAY_SETTINGS}, {"Sound", Settings.ACTION_SOUND_SETTINGS},
                {"Accounts", Settings.ACTION_SYNC_SETTINGS},
                {"Storage and reset", Settings.ACTION_INTERNAL_STORAGE_SETTINGS},
                {"Keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS}, {"Language", Settings.ACTION_LOCALE_SETTINGS},
                {"Date and time", Settings.ACTION_DATE_SETTINGS},
                {"Accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS},
                {"Security", Settings.ACTION_SECURITY_SETTINGS},
                {"System update", "android.settings.SYSTEM_UPDATE_SETTINGS"},
                {"Device details", Settings.ACTION_DEVICE_INFO_SETTINGS}};

        private Intent tvPage(String name) {
            for (String[] page : TV_PAGES) {
                if (!page[0].equals(name)) continue;
                Intent to = new Intent(page[1]);
                ResolveInfo r = getPackageManager().resolveActivity(to, 0);
                return r == null || !r.activityInfo.exported || r.activityInfo.packageName.endsWith("stubs") ? null : to;
            }
            return null;
        }

        private void tv(Popup p, String label, String page) {
            Intent to = tvPage(page);
            if (to == null) return;
            p.add(label, () -> leave(to), '\u203a');
            p.icon(page);
        }

        private void showGeneral() {
            Popup p = page("General", 0);
            p.about = "The overall setup of this TV: updates, storage, language, backup and more.";
            p.add("About this TV", () -> openTile("About this TV"), '\u203a');
            tv(p, "System update", "System update");
            tv(p, "Storage and reset", "Storage and reset");
            p.group(null);
            p.add("Apps", this::showOpen, '\u203a');
            p.add("Sleep timer", () -> showSleep(-1), '\u203a');
            int left = HomeService.sleepLeft();
            p.value(left == 0 ? "Off" : left + " minutes");
            p.group(null);
            tv(p, "Date and time", "Date and time");
            p.add("Language", this::showLanguages, '\u203a');
            tv(p, "Language of the TV", "Language");
            p.add("Backup", () -> showBackup(0), '\u203a');
            p.group(null);
            tv(p, "Device details", "Device details");
            p.add("TV settings", () -> leave(new Intent(Settings.ACTION_SETTINGS)), '\u203a');
            show(p);
        }

        private void showSound() {
            Popup p = page("Sound", 0);
            android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
            int music = android.media.AudioManager.STREAM_MUSIC, most = Math.max(1, audio.getStreamMaxVolume(music));
            if (!audio.isVolumeFixed()) {
                int steps = Math.min(20, most);
                slider(p, "Output volume", new Slide(Math.round(audio.getStreamVolume(music) * steps / (float) most), steps, "", "", v -> {
                    try {
                        audio.setStreamVolume(music, Math.round(v * most / (float) steps), 0);
                    } catch (SecurityException doNotDisturb) {
                        // The TV refuses while "do not disturb" is on.
                    }
                }));
            }
            flip(p, "Interface sounds", "sounds", 0, () -> {
                Sounds.load(getContext(), prefs);
                Sounds.pop();
            });
            p.group(null);
            tv(p, "Sound settings of the TV", "Sound");
            show(p);
        }

        private void showLooks(int focus) {
            int look = prefs.getInt(KEY_LOOK, 0), accent = prefs.getInt("accent", 0);
            int[] order = {Logic.LIGHT, Logic.DARK, Logic.AUTO};
            String[] names = {"Light", "Dark", "Auto"};
            Popup p = page("Appearance", focus < 0 ? look == Logic.LIGHT ? 0 : look == Logic.DARK ? 1 : 2 : focus);
            p.grid(null, "Appearance", 186, 178);
            for (int i = 0; i < 3; i++) {
                int pick = order[i];
                p.add(names[i], () -> {
                    setLook(pick);
                    showLooks(-1);
                }, pick == look ? '\u2713' : ' ');
            }
            p.group(null);
            slider(p, "Liquid Glass", new Slide(Look.glass, Look.GLASS, "Clear", "Tinted", v -> {
                prefs.edit().putInt("glass", v).apply();
                relook();
            }));
            p.grid("Theme", "Accent colour", 76, 104);
            for (int i = 0; i < Look.NAMES.length; i++) {
                int pick = i;
                p.add(Look.NAMES[i], () -> {
                    prefs.edit().putInt("accent", pick).apply();
                    relook();
                    if (Look.icons == IconStyle.TINTED) redrawIcons();
                    showLooks(ACCENT_AT + pick);
                }, i == accent ? '\u2713' : ' ');
                p.icon(Look.COLOURS[i]);
            }
            p.grid(null, "Icon style", 132, 158);
            for (int i = 0; i < IconStyle.NAMES.length; i++) {
                int pick = i;
                p.add(IconStyle.NAMES[i], () -> {
                    prefs.edit().putInt("icon_style", pick).apply();
                    Look.load(prefs);
                    redrawIcons();
                    showLooks(STYLE_AT + pick);
                }, i == Look.icons ? '\u2713' : ' ');
                p.icon(Icons.settings(i));
            }
            p.grid(null, "Folder colour", 76, 104);
            for (int i = 0; i <= Look.NAMES.length; i++) {
                int pick = i;
                p.add(i == 0 ? "Glass" : Look.NAMES[i - 1], () -> {
                    prefs.edit().putInt("folder_colour", pick).apply();
                    relook();
                    showLooks(FOLDER_AT + pick);
                }, i == prefs.getInt("folder_colour", 0) ? '\u2713' : ' ');
                p.icon(i == 0 ? 0xFFB9C3D0 : Look.COLOURS[i - 1]);
            }
            show(p);
        }

        // Where the parts of the page Appearance begin
        private static final int GLASS_AT = 3, ACCENT_AT = 4, STYLE_AT = ACCENT_AT + Look.NAMES.length, FOLDER_AT = STYLE_AT + IconStyle.NAMES.length;

        private void showDesk(int focus) {
            Popup p = page("Desktop & Dock", focus);
            p.group("Dock");
            slide(p, "Size", "dock_size", 1, "Small", "Large", this::applyDock);
            slide(p, "Magnification", "dock_zoom", 0, "Off", "Large", this::applyDock);
            p.group(null);
            choice(p, "Dock position on screen", "dock_side", BOTTOM, new String[]{"Bottom", "Left", "Right"}, this::applyDock, null);
            flip(p, "Automatically hide and show the Dock", "dock_hide", 0, this::applyDock);
            flip(p, "Animate opening apps", "dock_bounce", 1, this::applyDock);
            flip(p, "Show dots for open apps", "dock_dots", 1, this::applyDock);
            flip(p, "Recent apps in the Dock", "dock_recent", 1, this::applyDock);
            flip(p, "Finder in the Dock", "dock_finder", 1, this::applyDock);
            p.add("Folders in the Dock", () -> showDockFolders(0), '\u203a');
            int docked = 0;
            for (Object slot : slots) if (slot instanceof Folders.Folder) docked++;
            p.value(docked == 0 ? "None" : String.valueOf(docked));
            p.group("Desktops");
            p.add("Mission Control", () -> openTile("Mission Control"), '\u203a');
            p.add("Desktops", () -> showSpaces(-1), '\u203a');
            p.value(String.valueOf(spaces.size()));
            p.group("Widgets");
            p.add("On screen", () -> showPlaced(0), '\u203a');
            p.value(widgets.size() + " of " + Logic.MAX_WIDGETS);
            p.add("Widget gallery", this::showGallery, '\u203a');
            p.add("Make your own", this::showMake, '\u203a');
            p.add("Weather", () -> showWeather(0), '\u203a');
            p.add("Photos", () -> showPhotos(0), '\u203a');
            p.value(showing("photos") ? "On" : "Off");
            p.group(null);
            choice(p, "Placement", "widget_place", 1, new String[]{"Centre", "Top left", "Top", "Top right", "Right",
                    "Bottom right", "Bottom", "Bottom left", "Left"}, this::moveWidgets, null);
            choice(p, "Widget size", "widget_size", 0, new String[]{"Small", "Medium", "Large"}, this::moveWidgets, null);
            String[] styles = {"Analog", "Digital", "Both"};
            int style = Widgets.clockStyle(widgets), at = p.labels.size();
            p.add("Clock style", () -> drop(styles, style, pick -> {
                List<String> list = Widgets.withClock(widgets, pick);
                if (list.size() > Logic.MAX_WIDGETS) notice("Nothing added", "Take a widget off the screen first.");
                else saveWidgets(list);
                showDesk(at);
            }), 'v');
            p.value(style < 0 ? "Off" : styles[style]);
            choice(p, "Turn stacks", "stack_every", 2, Stacks.NAMES, this::moveWidgets, null);
            show(p);
        }

        private void showDockFolders(int focus) {
            section = "Desktop & Dock";
            if (folders.isEmpty()) {
                notice("No folders yet", "Make one in All apps: hold OK on an app, then Move to folder.");
                return;
            }
            Popup p = panel("Folders in the Dock", focus, to(section, "Folders in the Dock"));
            for (int i = 0; i < folders.size(); i++) {
                Folders.Folder f = folders.get(i);
                int at = i;
                p.add(f.name, () -> {
                    if (!dockFolder(f)) notice("No room left", "The Dock holds " + DOCK_FOLDERS + " folders. Remove one first.");
                    showDockFolders(at);
                }, dockFolders().contains(f.name) ? '1' : '0');
                p.icon("Folder");
            }
            show(p);
        }

        // ---- the parts a page is made of ----------------------------------------------------------------------

        /** One of several fixed choices, saved by its number: OK opens a pop-up menu. */
        private void choice(Popup p, String label, String key, int standard, String[] names, Runnable changed, Runnable again) {
            int now = Logic.clamp(prefs.getInt(key, standard), 0, names.length - 1);
            Runnable back = again != null ? again : to(p.section, label);
            p.add(label, () -> drop(names, now, pick -> {
                prefs.edit().putInt(key, pick).apply();
                changed.run();
                back.run();
            }), 'v');
            p.value(names[now]);
        }

        private void drop(String[] names, int now, java.util.function.IntConsumer then) {
            Popup menu = new Popup("");
            for (int i = 0; i < names.length; i++) {
                int pick = i;
                menu.add(names[i], () -> then.accept(pick), i == now ? '\u2713' : ' ');
            }
            menu.focus = Math.max(0, now);
            drop = menu;
        }

        /** A switch for a setting that is 0 or 1. */
        private void flip(Popup p, String label, String key, int standard, Runnable changed) {
            boolean on = prefs.getInt(key, standard) == 1;
            Runnable again = to(p.section, label);
            p.add(label, () -> {
                prefs.edit().putInt(key, on ? 0 : 1).apply();
                changed.run();
                again.run();
            }, on ? '1' : '0');
        }

        private void slider(Popup p, String label, Slide s) {
            p.slides.put(p.labels.size(), s);
            p.add(label, () -> { }, 's');
        }

        /** A slider with three places, saved as 0, 1 or 2. */
        private void slide(Popup p, String label, String key, int standard, String low, String high, Runnable changed) {
            slider(p, label, new Slide(Logic.clamp(prefs.getInt(key, standard), 0, 2), 2, low, high, v -> {
                prefs.edit().putInt(key, v).apply();
                changed.run();
            }));
        }

        // ---- the window ---------------------------------------------------------------------------------------

        private static final float WIN_W = 1480, WIN_H = 916, SIDE_W = 464, BAR_H = 104, SIDE_ROW = 60;

        /** A page has come into the window: it keeps its place when it is only drawn anew. */
        private void arrive(Popup p) {
            p.pane = new Pane(p.labels.size(), p.groups, WIN_W - SIDE_W - 80, p.about != null ? 262
                    : "Wallpaper".equals(p.section) ? 222 : 8);
            p.focus = Logic.clamp(p.focus, 0, Math.max(0, p.labels.size() - 1));
            Popup old = popup != null ? popup : null;
            if (old == null || !old.title.equals(p.title)) {
                paneScroll = 0;
                paneIn = 0;
            }
            placeSide();
            grabbed = false;
        }

        /** Shows the page of the entry the sidebar stands on. */
        private void peek() {
            if (popup != null && popup.page && inSide && sideAt >= 0 && !SIDE[sideAt].equals(section)) visit(SIDE[sideAt]);
        }

        private void placeSide() {
            for (int i = 0; i < SIDE.length; i++) if (SIDE[i].equals(section)) sideAt = i;
        }

        private void moveWindow(int dx, int dy) {
            if (drop != null) {
                drop.focus = Logic.clamp(drop.focus + dy, 0, drop.labels.size() - 1);
                return;
            }
            if (inSide) {
                if (dx > 0) enterPane();
                else if (dy != 0) {
                    sideAt = Logic.clamp(sideAt + dy, -1, SIDE.length - 1);
                    removeCallbacks(peek);
                    postDelayed(peek, 110);   // whoever runs down the list need not build every page
                }
                return;
            }
            Slide s = popup.slides.get(popup.focus);
            if (s != null && (dx > 0 || dx < 0 && grabbed)) {   // Left alone leads to the sidebar and changes nothing
                grabbed = true;
                int to = Logic.clamp(s.at + dx, 0, s.most);
                if (to != s.at) s.set.accept(s.at = to);
                return;
            }
            grabbed = false;
            int to = popup.pane.move(popup.focus, dx, dy);
            if (to >= 0) popup.focus = to;
            else if (!Kids.on(prefs)) inSide = true;
        }

        private void enterPane() {
            removeCallbacks(peek);
            if (sideAt < 0) {
                askSearch();
                return;
            }
            if (!SIDE[sideAt].equals(section)) visit(SIDE[sideAt]);
            inSide = popup == null || popup.labels.isEmpty();
        }

        private void clickWindow() {
            if (drop != null) {
                Runnable r = drop.actions.get(drop.focus);
                drop = null;
                r.run();
            } else if (inSide) enterPane();
            else if (!popup.actions.isEmpty()) {
                char mark = popup.marks.charAt(popup.focus);
                if (mark == 's') grabbed = !grabbed;
                if (mark == '0' || mark == '1') flipAt = SystemClock.uptimeMillis();
                popup.actions.get(popup.focus).run();
            }
        }

        private String describeWindow() {
            if (drop != null) return Text.t(drop.labels.get(drop.focus)) + (drop.marks.charAt(drop.focus) == ' ' ? ""
                    : ", " + Text.t("selected")) + ", " + Text.t(drop.focus + 1 + " of " + drop.labels.size());
            if (inSide) return sideAt < 0 ? Text.t("Search") : Text.t(SIDE[sideAt]) + ", " + Text.t(sideAt + 1 + " of " + SIDE.length);
            if (popup.labels.isEmpty()) return Text.t(popup.title);
            char mark = popup.marks.charAt(popup.focus);
            String value = popup.values.get(popup.focus);
            Slide s = popup.slides.get(popup.focus);
            return Text.t(popup.title) + ". " + Text.t(popup.labels.get(popup.focus))
                    + (value == null ? "" : ", " + Text.t(value))
                    + (s == null ? "" : ", " + Math.round(100f * s.at / s.most) + "%")
                    + (mark == '\u2713' ? ", " + Text.t("selected") : mark == '1' ? ", " + Text.t("On") : mark == '0' ? ", " + Text.t("Off") : "")
                    + ", " + Text.t(popup.focus + 1 + " of " + popup.labels.size());
        }

        /** The Settings window, twice the size of the Mac's own. Tells whether something still moves. */
        private boolean drawWindow(Canvas c, Popup p, float k) {
            boolean opening = popup != null, moving = false;
            float a = popupIn, x = (W - WIN_W) / 2, y = 92;
            paint.setColor(fade(0x40000000, a));
            c.drawRect(0, 0, W, H, paint);
            c.save();
            float s = opening ? spring(a) : 1, z = opening ? 0.86f + 0.14f * s : 0.96f + 0.04f * a;
            c.translate((fromX - W / 2f) * (1 - s) * 0.2f, (fromY - H / 2f) * (1 - s) * 0.2f);
            c.scale(z, z, W / 2f, H / 2f);
            rect.set(x, y, x + WIN_W, y + WIN_H);
            glass(c, rect, 44, a, dark ? 0xC7222430 : 0xC2EDEFF6);
            // The sidebar is clear glass; the page lies on a solid ground.
            scratch.reset();
            scratch.addRoundRect(x + SIDE_W, y + 1.5f, x + WIN_W - 1.5f, y + WIN_H - 1.5f,
                    new float[]{0, 0, 43, 43, 43, 43, 0, 0}, Path.Direction.CW);
            paint.setColor(fade(dark ? 0xF51F2023 : 0xFAFFFFFF, a));
            c.drawPath(scratch, paint);
            int[] lights = {0xFFFF5F57, 0xFFFEBC2E, 0xFF28C840};
            for (int i = 0; i < 3; i++) {
                paint.setColor(fade(lights[i], a));
                c.drawCircle(x + 52 + i * 46, y + 52, 14, paint);
            }
            moving |= drawSide(c, x, y, a, k);
            moving |= drawPane(c, p, x + SIDE_W, y, a, k);
            if (drop != null && opening) drawDrop(c, p, x + SIDE_W + 40, y);
            c.restore();
            return moving;
        }

        private boolean drawSide(Canvas c, float x, float y, float a, float k) {
            boolean kids = Kids.on(prefs);
            boolean search = inSide && sideAt < 0 && !kids;
            float left = x + 20, right = x + SIDE_W - 20;
            if (!kids) {
                paint.setColor(fade(search ? Look.accent : dark ? 0x2EFFFFFF : 0x1A000000, a));
                c.drawRoundRect(left, y + 106, right, y + 160, 27, 27, paint);
                int ink = fade(search ? Look.ink : fgDim, a);
                Glyphs.symbol(c, "Search", left + 14, y + 117, 32, ink);
                label(c, "Search", left + 56, y + 142, 26, regular, ink, Paint.Align.LEFT);
            }
            float top = y + 176, room = WIN_H - 176 - 18, total = SIDE.length * SIDE_ROW + GAPS.size() * 26;
            float at = Math.max(0, sideAt) * SIDE_ROW;
            for (int i = 0; i <= sideAt; i++) if (GAPS.contains(SIDE[i])) at += 26;
            float want = Math.max(0, Math.min(total - room, at - room / 2 + SIDE_ROW / 2));
            sideScroll = ease(sideScroll, want, k);
            c.save();
            c.clipRect(x, top, x + SIDE_W, top + room);
            float row = top - sideScroll;
            for (int i = 0; i < SIDE.length; i++) {
                if (kids && !SIDE[i].equals("Kids mode")) continue;
                if (GAPS.contains(SIDE[i]) && !kids) row += 26;
                if (row > top - SIDE_ROW && row < top + room) {
                    boolean on = i == sideAt, lit = on && inSide;
                    if (on) {
                        paint.setColor(fade(lit ? Look.accent : dark ? 0x24FFFFFF : 0x1F000000, a));
                        c.drawRoundRect(left, row, right, row + SIDE_ROW - 2, 18, 18, paint);
                    }
                    Glyphs.draw(c, SIDE[i], left + 16, row + 9, 40, fade(fg, a));
                    label(c, fit(SIDE[i], 26, on ? medium : regular, right - left - 90), left + 72, row + 38, 26, on ? medium : regular,
                            fade(lit ? Look.ink : fg, a), Paint.Align.LEFT);
                }
                row += SIDE_ROW;
            }
            c.restore();
            return sideScroll != want;
        }

        private boolean drawPane(Canvas c, Popup p, float x, float y, float a, float k) {
            float room = WIN_H - BAR_H, left = x + 40, wide = WIN_W - SIDE_W - 80, top = y + BAR_H;
            paneIn = ease(paneIn, 1, k);
            float want = inSide ? paneScroll : p.pane.scroll(paneScroll, p.focus, room - 10);
            paneScroll = ease(paneScroll, want, k);
            float in = a * paneIn;
            boolean nested = p.section == null;
            // Back and the name of the page
            float cap = nested ? 88 : 24;
            if (nested) {
                paint.setColor(fade(dark ? 0x1FFFFFFF : 0x12000000, a));
                c.drawCircle(left + 28, y + 54, 30, paint);
                chevron(c, left + 28, y + 54, -7, 11, fade(fg, a), 4);
            }
            if (p.about == null || nested || paneScroll > 150) {
                label(c, fit(p.title, 30, bold, wide - 110), left + cap - 24, y + 65, 30, bold, fade(fg, a), Paint.Align.LEFT);
            }
            c.save();
            c.clipRect(x, top, x + WIN_W - SIDE_W, y + WIN_H - 2);
            c.translate((1 - paneIn) * 26, -paneScroll);
            int card = fade(dark ? 0xFF2A2B2F : 0xFFF3F4F6, in), line = fade(dark ? 0x1FFFFFFF : 0x17000000, in);
            if (p.about != null) drawAbout(c, p, left, top, wide, card, in);
            else if ("Wallpaper".equals(p.section)) drawPaper(c, left, top, wide, in);
            for (int g = 0; g < p.groups.size(); g++) {
                Pane.Group group = p.groups.get(g);
                float[] box = p.pane.cards[g];
                if (box[1] == 0) continue;
                float gy = top + box[0];
                if (gy - paneScroll > y + WIN_H || gy + box[1] - paneScroll < top - Pane.HEAD) continue;
                if (group.head != null) label(c, group.head, left + 20, gy - 18, 28, bold, fade(fg, in), Paint.Align.LEFT);
                boolean bare = group.grid() && group.side == null;
                if (!bare) {
                    paint.setColor(card);
                    c.drawRoundRect(left, gy, left + wide, gy + box[1], 28, 28, paint);
                }
                if (group.side != null) label(c, fit(group.side, 27, regular, 300), left + 24, gy + 50, 27, regular, fade(fg, in), Paint.Align.LEFT);
                boolean icons = !group.grid();
                for (int i = group.from; i < p.pane.end(g) && icons; i++) icons = p.icons.get(i) != null
                        && "\u203a !".indexOf(p.marks.charAt(i)) >= 0 | p.icons.get(i) instanceof App;
                for (int i = group.from; i < p.pane.end(g); i++) {
                    float[] r = p.pane.at[i];
                    float rx = left + r[0], ry = top + r[1];
                    if (ry - paneScroll > y + WIN_H || ry + r[3] - paneScroll < top) continue;
                    boolean on = i == p.focus && !inSide;
                    if (group.grid()) drawTile(c, p, i, rx, ry, r[2], r[3], on, bare, in);
                    else {
                        if (i > group.from && !on && !(i - 1 == p.focus && !inSide)) {
                            paint.setColor(line);
                            c.drawRect(rx + (icons ? 84 : 24), ry, rx + wide - 24, ry + 1.5f, paint);
                        }
                        drawRow(c, p, i, rx, ry, wide, on, icons, in);
                    }
                }
            }
            c.restore();
            if (p.pane.height > room) {   // the scroll bar
                float full = room - 40, length = full * room / p.pane.height, from = top + 10 + (full - length) * paneScroll / (p.pane.height - room);
                paint.setColor(fade(dark ? 0x4DFFFFFF : 0x40000000, a));
                c.drawRoundRect(x + WIN_W - SIDE_W - 16, from, x + WIN_W - SIDE_W - 8, from + length, 4, 4, paint);
            }
            return paneScroll != want || paneIn != 1 || SystemClock.uptimeMillis() - flipAt < 220;
        }

        /** The card at the top of a page: its sign, its name and what it is for. */
        private void drawAbout(Canvas c, Popup p, float left, float top, float wide, int card, float a) {
            paint.setColor(card);
            c.drawRoundRect(left, top + 8, left + wide, top + 240, 28, 28, paint);
            float mid = left + wide / 2;
            Glyphs.draw(c, p.title, mid - 46, top + 30, 92, fade(fg, a));
            label(c, p.title, mid, top + 172, 40, bold, fade(fg, a), Paint.Align.CENTER);
            label(c, fit(p.about, 24, regular, wide - 60), mid, top + 212, 24, regular, fade(fgDim, a), Paint.Align.CENTER);
        }

        /** The wallpaper of this desktop, and its name. */
        private void drawPaper(Canvas c, float left, float top, float wide, float a) {
            scratch.reset();
            scratch.addRoundRect(left, top + 8, left + 320, top + 188, 18, 18, Path.Direction.CW);
            c.save();
            c.clipPath(scratch);
            if (wallpaper != null) {
                rect.set(left, top + 8, left + 320, top + 188);
                icons.setAlpha(Math.round(255 * a));
                c.drawBitmap(wallpaper, null, rect, icons);
            }
            c.restore();
            String id = Wallpapers.choice(getContext());
            int own = Arrays.asList(Wallpapers.IDS).indexOf(id);
            String name = id.equals(Wallpapers.SLIDES) ? "Slideshow" : id.equals(Wallpapers.DYNAMIC) ? "Dynamic"
                    : id.equals("own") ? "My wallpaper" : id.equals("picked") ? "My picture"
                    : id.startsWith(Wallpapers.SET) ? id.substring(Wallpapers.SET.length())
                    : id.startsWith(Wallpapers.FILE) ? Wallpapers.title(id.substring(Wallpapers.FILE.length()))
                    : own >= 0 ? Wallpapers.NAMES[own] : "Wallpaper";
            label(c, fit(name, 34, bold, wide - 370), left + 352, top + 84, 34, bold, fade(fg, a), Paint.Align.LEFT);
            label(c, id.startsWith(Wallpapers.SET) || id.equals(Wallpapers.DYNAMIC) ? "Changes with the day"
                    : spaces.size() > 1 ? nameOf(spaces.get(Math.max(0, Spaces.at(spaces, prefs.getInt("space", 1))))) : "In use",
                    left + 352, top + 124, 25, regular, fade(fgDim, a), Paint.Align.LEFT);
        }

        private void drawRow(Canvas c, Popup p, int i, float x, float y, float w, boolean on, boolean icons, float a) {
            if (on) {
                paint.setColor(fade(Look.accent, a));
                c.drawRoundRect(x + 4, y + 4, x + w - 4, y + Pane.ROW - 4, 24, 24, paint);
            }
            char mark = p.marks.charAt(i);
            int ink = fade(on ? Look.ink : mark == '!' ? 0xFFFF453A : fg, a);
            int soft = fade(on ? (Look.ink & 0xFFFFFF) | 0xD9000000 : fgDim, a);
            float left = x + 24, right = x + w - 24, mid = y + Pane.ROW / 2, text = mid + 10;
            if (icons) {
                float all = popupIn;
                popupIn = a;   // the icon fades with its page
                drawRowIcon(c, p.icons.get(i), left - 2, mid - 23, 46, ink);
                popupIn = all;
                left += 62;
            }
            if (mark == '\u203a') {
                chevron(c, right - 6, mid, 7, 8, soft, 3);
                right -= 30;
            } else if (mark == 'v') {
                paint.setColor(fade(on ? 0x40FFFFFF : dark ? 0x24FFFFFF : 0x14000000, a));
                c.drawCircle(right - 16, mid, 19, paint);
                updown(c, right - 16, mid, ink);
                right -= 48;
            } else if (mark == '0' || mark == '1') {
                drawSwitch(c, right - 74, mid - 17, mark == '1', on, i == p.focus, a);
                right -= 92;
            } else if (mark == '\u2713') {
                label(c, "\u2713", right, text, 30, medium, on ? ink : fade(Look.accent, a), Paint.Align.RIGHT);
                right -= 44;
            }
            Slide s = p.slides.get(i);
            if (s != null) {
                float from = right - 400;
                paint.setColor(fade(on ? 0x59FFFFFF : dark ? 0x33FFFFFF : 0x24000000, a));
                c.drawRoundRect(from, mid - 11, right, mid - 3, 4, 4, paint);
                float knob = from + 18 + (right - from - 36) * s.at / s.most;
                paint.setColor(on ? ink : fade(Look.accent, a));
                c.drawRoundRect(from, mid - 11, knob, mid - 3, 4, 4, paint);
                paint.setColor(fade(0x33000000, a));
                c.drawRoundRect(knob - 21, mid - 19, knob + 21, mid + 8, 14, 14, paint);
                paint.setColor(fade(0xFFFFFFFF, a));
                float big = on && grabbed ? 6 : 0;
                c.drawRoundRect(knob - 20 - big, mid - 20 - big, knob + 20 + big, mid + 6 + big, 13 + big, 13 + big, paint);
                label(c, s.low, from, mid + 29, 18, regular, soft, Paint.Align.LEFT);
                label(c, s.high, right, mid + 29, 18, regular, soft, Paint.Align.RIGHT);
                right = from - 20;
            }
            String value = p.values.get(i);
            if (value != null) {
                value = fit(value, 27, regular, (right - left) * 0.55f);
                label(c, value, right, text, 27, regular, mark == 'v' ? ink : soft, Paint.Align.RIGHT);
                right -= this.text.measureText(value) + 24;
            }
            label(c, fit(p.labels.get(i), 27, regular, right - left), left, text, 27, regular, ink, Paint.Align.LEFT);
        }

        private void drawSwitch(Canvas c, float x, float y, boolean on, boolean focused, boolean mine, float a) {
            float t = mine ? Math.min(1, (SystemClock.uptimeMillis() - flipAt) / 200f) : 1, at = on ? t : 1 - t;
            paint.setColor(fade(focused ? on ? 0xFFFFFFFF : 0x4DFFFFFF : on ? Look.accent : dark ? 0x33FFFFFF : 0x24000000, a));
            c.drawRoundRect(x, y, x + 74, y + 34, 17, 17, paint);
            float knob = x + 3 + 26 * at;
            paint.setColor(fade(focused && on ? Look.accent : 0xFFFFFFFF, a));
            c.drawRoundRect(knob, y + 3, knob + 42, y + 31, 14, 14, paint);
        }

        /** An arrow head: {@code w} to the right or, below zero, to the left. */
        private void chevron(Canvas c, float x, float y, float w, float h, int ink, float line) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(line);
            paint.setColor(ink);
            c.drawLine(x - w / 2, y - h, x + w / 2, y, paint);
            c.drawLine(x + w / 2, y, x - w / 2, y + h, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void updown(Canvas c, float x, float y, int ink) {
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(3);
            paint.setColor(ink);
            for (int by : new int[]{-1, 1}) {
                c.drawLine(x - 5, y + 4 * by, x, y + 9 * by, paint);
                c.drawLine(x, y + 9 * by, x + 5, y + 4 * by, paint);
            }
        }

        /** One picture of a grid with its name: a wallpaper, a look, a colour or an icon. */
        private void drawTile(Canvas c, Popup p, int i, float x, float y, float w, float h, boolean on, boolean wide, float a) {
            boolean chosen = p.marks.charAt(i) == '\u2713';
            Object icon = p.icons.get(i);
            float mid = x + w / 2;
            int ring = on ? Look.accent : chosen ? dark ? 0xCCFFFFFF : 0x99000000 : 0;
            if (icon instanceof Integer) {
                paint.setColor(fade((Integer) icon, a));
                c.drawCircle(mid, y + 42, 23, paint);
                if (chosen) {
                    paint.setColor(fade(0xFFFFFFFF, a));
                    c.drawCircle(mid, y + 42, 8, paint);
                }
                outline(c, mid - 23, y + 19, 46, 46, 23, on ? dark ? 0xFFFFFFFF : 0xFF1C1C1E : 0, a);
                if (on || chosen && inSide) label(c, p.labels.get(i), mid, y + 92, 20, medium, fade(fg, a), Paint.Align.CENTER);
                return;
            }
            float pw, ph, top = y + (wide ? 10 : 20);
            if (wide) {
                pw = w - 24;
                ph = pw * 9 / 16;
            } else {
                pw = icon instanceof Bitmap ? 84 : 148;
                ph = 84;
                if (!(icon instanceof Bitmap)) ph = 96;
            }
            float px = mid - pw / 2;
            if (wide || !(icon instanceof Bitmap)) {
                scratch.reset();
                scratch.addRoundRect(px, top, px + pw, top + ph, 16, 16, Path.Direction.CW);
                c.save();
                c.clipPath(scratch);
                rect.set(px, top, px + pw, top + ph);
                if (icon instanceof Bitmap) {
                    icons.setAlpha(Math.round(255 * a));
                    c.drawBitmap((Bitmap) icon, null, rect, icons);
                } else if (wide) {
                    paint.setColor(fade(dark ? 0xFF2A2B2F : 0xFFE9EAEE, a));
                    c.drawRect(rect, paint);
                    if (icon != null) Glyphs.draw(c, (String) icon, mid - 32, top + ph / 2 - 32, 64, fade(fg, a));
                } else {
                    boolean auto = p.labels.get(i).equals("Auto");
                    drawSample(c, px, top, pw, ph, !auto && p.labels.get(i).equals("Dark"), a);
                    if (auto) {
                        c.clipRect(mid, top, px + pw, top + ph);
                        drawSample(c, px, top, pw, ph, true, a);
                    }
                }
                c.restore();
                outline(c, px, top, pw, ph, 16, ring, a);
            } else {
                rect.set(px - 8, top - 8, px + pw + 8, top + ph + 8);
                icons.setAlpha(Math.round(255 * a));
                c.drawBitmap((Bitmap) icon, null, rect, icons);
                outline(c, px, top, pw, ph, 22, ring, a);
            }
            label(c, fit(p.labels.get(i), 22, on || chosen ? medium : regular, w - 16), mid, top + ph + 34, 22, on || chosen ? medium : regular,
                    fade(fg, a), Paint.Align.CENTER);
        }

        private void outline(Canvas c, float x, float y, float w, float h, float radius, int colour, float a) {
            if (colour == 0) return;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(6);
            paint.setColor(fade(colour, a));
            c.drawRoundRect(x - 6, y - 6, x + w + 6, y + h + 6, radius + 6, radius + 6, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        /** A little desktop with a window on it, as the Mac shows its light and dark look. */
        private void drawSample(Canvas c, float x, float y, float w, float h, boolean night, float a) {
            paint.setColor(fade(night ? 0xFF16245C : 0xFF6FB4F2, a));
            c.drawRect(x, y, x + w, y + h, paint);
            paint.setColor(fade(night ? 0xFF2F4DB0 : 0xFFBFE0FB, a));
            c.drawCircle(x + w * 0.2f, y + h * 1.1f, h * 0.8f, paint);
            paint.setColor(fade(Look.accent, a));
            c.drawRoundRect(x + 12, y + 14, x + w - 34, y + 34, 8, 8, paint);
            paint.setColor(fade(night ? 0xFF1C1C1E : 0xFFFFFFFF, a));
            c.drawRoundRect(x + w * 0.36f, y + 46, x + w + 20, y + h + 20, 12, 12, paint);
            int[] lights = {0xFFFF5F57, 0xFFFEBC2E, 0xFF28C840};
            for (int i = 0; i < 3; i++) {
                paint.setColor(fade(lights[i], a));
                c.drawCircle(x + w * 0.36f + 16 + i * 15, y + 62, 5, paint);
            }
        }

        /** The pop-up menu lies over its row, the present choice on the row itself where there is room. */
        private void drawDrop(Canvas c, Popup p, float left, float y) {
            float wide = WIN_W - SIDE_W - 80, row = 60;
            int rows = Math.min(10, drop.labels.size()), first = Logic.clamp(drop.focus - rows / 2, 0, drop.labels.size() - rows);
            text.setTypeface(regular);
            text.setTextSize(27 * big);
            float w = 240;
            for (String s : drop.labels) w = Math.max(w, Math.min(560, text.measureText(Text.t(s)) + 104));
            float h = rows * row + 24, x = left + wide - 24 - w;
            float top = y + BAR_H + p.pane.at[p.focus][1] - paneScroll + 8 - (drop.focus - first) * row - 12;
            top = Math.max(y + 24, Math.min(y + WIN_H - 24 - h, top));
            rect.set(x, top, x + w, top + h);
            glass(c, rect, 26, 1, dark ? 0xE62B2C33 : 0xEBF7F7FA);
            for (int i = first; i < first + rows; i++) {
                float ry = top + 12 + (i - first) * row;
                boolean on = i == drop.focus;
                if (on) {
                    paint.setColor(Look.accent);
                    c.drawRoundRect(x + 12, ry, x + w - 12, ry + row, 16, 16, paint);
                }
                int ink = on ? Look.ink : fg;
                if (drop.marks.charAt(i) == '\u2713') label(c, "\u2713", x + 28, ry + 40, 27, medium, ink, Paint.Align.LEFT);
                label(c, fit(drop.labels.get(i), 27, regular, w - 90), x + 66, ry + 40, 27, regular, ink, Paint.Align.LEFT);
            }
        }

        /** Night Shift: on by hand for a while, or every day between two hours. */
        private void showShift(int focus) {
            Plan plan = Plan.SHIFT;
            int picked = plan.picked(getContext());
            section = "Displays";
            Popup p = panel("Night Shift", focus < 0 ? picked : focus, to(section, "Night Shift"));
            times(p, plan, pick -> {
                if (setPlan(plan, pick)) showShift(pick);
            }, () -> showShift(4));
            slide(p, "Warmth", "shift_warmth", 1, "Less", "More", HomeService::shift);
            show(p);
        }

        /** The first five entries of Night Shift and of every Focus mode. */
        private void times(Popup p, Plan plan, java.util.function.IntConsumer pick, Runnable back) {
            int picked = plan.picked(getContext());
            p.add("Off", () -> pick.accept(0), plan.on(getContext()) ? ' ' : '\u2713');
            p.add("Until I turn it off", () -> pick.accept(1), picked == 1 ? '\u2713' : ' ');
            p.add("For 1 hour", () -> pick.accept(2), picked == 2 ? '\u2713' : ' ');
            p.add("Until tomorrow", () -> pick.accept(3), picked == 3 ? '\u2713' : ' ');
            p.group(null);
            String times = plan.times(getContext());
            p.add("Schedule", () -> showHours(plan, 0, back), '\u203a');
            p.value(times.isEmpty() ? "Off" : times);
        }

        private static final String ADD_FOCUS = "Add Focus\u2026";

        /** All Focus modes. */
        private void showFocus(int focus) {
            Popup p = page("Focus", focus);
            p.about = "Keeps banners away and can change the look and the desktop.";
            List<Focus> list = Focus.all(getContext());
            for (Focus f : list) {
                int at = p.labels.size();
                p.add(f.name, () -> showMode(f.id, 0, at), '\u203a');
                p.icon(f.icon());
                String times = f.plan().times(getContext());
                p.value(focusNow != null && focusNow.id == f.id ? "On" : times.isEmpty() ? "Off" : times);
            }
            p.group(null);
            if (list.size() < Focus.MAX) p.add(ADD_FOCUS, this::showNewFocus, '\u203a');
            show(p);
        }

        private void showNewFocus() {
            section = "Focus";
            List<Focus> list = Focus.all(getContext());
            Popup p = panel("Add Focus\u2026", 0, () -> showFocus(list.size()));
            for (int i = 1; i < Focus.KINDS.length; i++) {
                int kind = i;
                String name = Focus.KINDS[i];
                boolean own = i == Focus.KINDS.length - 1, there = false;
                for (Focus f : list) there |= f.kind == kind;
                if (there && !own) continue;
                p.add(name, () -> {
                    if (!own) {
                        addFocus(name, kind);
                        return;
                    }
                    dismiss();
                    new MacAlert(getContext(), dark, "Custom", "Give the Focus a name.").icon("Custom").askText("Name", "Add", s -> {
                        if (s.trim().isEmpty()) showNewFocus();
                        else addFocus(s.trim().length() > 30 ? s.trim().substring(0, 30) : s.trim(), kind);
                    });
                });
            }
            show(p);
        }

        private void addFocus(String name, int kind) {
            List<Focus> list = Focus.all(getContext());
            if (list.size() >= Focus.MAX) return;
            Focus f = new Focus(Focus.free(list), name, kind);
            if (name.equals("Movie") || name.equals("Sleep")) f.look = Logic.DARK;
            f.shift = name.equals("Sleep");
            list.add(f);
            Focus.save(getContext(), list);
            showMode(f.id, 0, list.size() - 1);
        }

        private void changeFocus(int id, java.util.function.Consumer<Focus> how) {
            List<Focus> list = Focus.all(getContext());
            Focus f = Focus.find(list, id);
            if (f == null) return;
            boolean on = focusNow != null && focusNow.id == id;
            if (on) endFocus();   // and begins again with the change
            how.accept(f);
            Focus.save(getContext(), list);
            checkFocus();
        }

        /** One Focus mode: when it is on, and what it changes. {@code at}: its place in the list. */
        private void showMode(int id, int focus, int at) {
            Focus f = Focus.find(Focus.all(getContext()), id);
            section = "Focus";
            if (f == null) {
                showFocus(0);
                return;
            }
            Popup p = panel(f.name, focus, () -> showFocus(at));
            times(p, f.plan(), pick -> {
                setFocus(id, pick);
                showMode(id, pick, at);
            }, () -> showMode(id, 4, at));
            p.group("While it is on");
            p.add("Allowed notifications", () -> showAllowed(id, 0, at), '\u203a');
            p.value(f.apps.isEmpty() ? "None" : f.apps.size() == 1 ? "1 app" : f.apps.size() + " apps");
            String[] looks = {"No change", "Auto", "Light", "Dark"};
            p.add("Appearance", () -> drop(looks, f.look + 1, pick -> {
                changeFocus(id, x -> x.look = pick - 1);
                showMode(id, 6, at);
            }), 'v');
            p.value(looks[f.look + 1]);
            String[] desks = new String[spaces.size() + 1];
            desks[0] = "No change";
            for (int i = 0; i < spaces.size(); i++) desks[i + 1] = nameOf(spaces.get(i));
            int desk = f.space == 0 ? 0 : Spaces.at(spaces, f.space) + 1;
            p.add("Desktop", () -> drop(desks, desk, pick -> {
                changeFocus(id, x -> x.space = pick == 0 ? 0 : spaces.get(pick - 1).id);
                showMode(id, 7, at);
            }), 'v');
            p.value(desks[desk]);
            p.add("Night Shift", () -> {
                changeFocus(id, x -> x.shift = !x.shift);
                showMode(id, 8, at);
            }, f.shift ? '1' : '0');
            if (id != 1) {
                p.group(null);
                p.add("Rename", () -> {
                    dismiss();
                    new MacAlert(getContext(), dark, f.name, "Give the Focus a name.").icon(f.icon()).askText("Name", "Done", s -> {
                        if (!s.trim().isEmpty()) changeFocus(id, x -> x.name = s.trim().length() > 30 ? s.trim().substring(0, 30) : s.trim());
                        showMode(id, 9, at);
                    });
                });
                p.add("Remove", () -> {
                    f.plan().clear(getContext());
                    checkFocus();
                    List<Focus> list = Focus.all(getContext());
                    list.removeIf(x -> x.id == id);
                    Focus.save(getContext(), list);
                    showFocus(0);
                }, '!');
            }
            show(p);
        }

        private void showAllowed(int id, int focus, int from) {
            Focus f = Focus.find(Focus.all(getContext()), id);
            Popup p = panel("Allowed notifications", focus, () -> showMode(id, 5, from));
            for (int i = 0; i < whole.size(); i++) {
                App a = whole.get(i);
                int at = i;
                p.add(a.label, () -> {
                    changeFocus(id, x -> {
                        if (!x.apps.remove(a.pkg)) x.apps.add(a.pkg);
                    });
                    showAllowed(id, at, from);
                }, f != null && f.apps.contains(a.pkg) ? '1' : '0');
                p.icon(a);
            }
            show(p);
        }

        private void setFocus(int id, int pick) {
            if (pick == 0) Plan.focus(id).stop(getContext());
            else Focus.start(getContext(), id, pick);
            checkFocus();
        }

        /** Puts back what the Focus that was on had changed, unless the owner has changed it again since. */
        private void endFocus() {
            int look = prefs.getInt("focus_was_look", -1), space = prefs.getInt("focus_was_space", 0);
            int looks = prefs.getInt("focus_look", -1), there = prefs.getInt("focus_space", 0);
            boolean shift = prefs.getInt("focus_was_shift", 0) == 1;
            prefs.edit().putInt("focus_on", 0).remove("focus_was_look").remove("focus_was_space").remove("focus_was_shift")
                    .remove("focus_look").remove("focus_space").apply();
            focusNow = null;
            if (look >= 0 && prefs.getInt(KEY_LOOK, 0) == looks) setLook(look);
            if (space > 0 && prefs.getInt("space", 1) == there && Spaces.at(spaces, space) >= 0) openSpace(space, -1);
            if (shift) {
                Plan.SHIFT.stop(getContext());
                HomeService.shift();
            }
        }

        /** Notices when a Focus begins or ends, by hand or by its hours. */
        private void checkFocus() {
            Focus f = Focus.active(getContext());
            int id = f == null ? 0 : f.id;
            if (id != prefs.getInt("focus_on", 0)) {
                endFocus();
                prefs.edit().putInt("focus_on", id).apply();
                if (f != null && f.look >= 0) {
                    prefs.edit().putInt("focus_was_look", prefs.getInt(KEY_LOOK, 0)).putInt("focus_look", f.look).apply();
                    setLook(f.look);
                }
                if (f != null && f.space > 0 && f.space != prefs.getInt("space", 1) && Spaces.at(spaces, f.space) >= 0) {
                    prefs.edit().putInt("focus_was_space", prefs.getInt("space", 1)).putInt("focus_space", f.space).apply();
                    openSpace(f.space, 1);
                }
                if (f != null && f.shift && HomeService.connected && !Plan.SHIFT.on(getContext())) {
                    prefs.edit().putInt("focus_was_shift", 1).apply();
                    Plan.SHIFT.start(getContext(), 1);
                    HomeService.shift();
                }
            }
            focusNow = f;
            invalidate();
        }

        /** Switches a plan; 0 is off. Tells whether it can work here. */
        private boolean setPlan(Plan plan, int pick) {
            if (pick == 0) plan.stop(getContext());
            else if (plan == Plan.SHIFT && !HomeService.connected) return needHelper();
            else plan.start(getContext(), pick);
            if (plan == Plan.SHIFT) HomeService.shift();
            invalidate();
            return true;
        }

        private boolean needHelper() {
            dismiss();
            notice("Night Shift needs the helper", "Turn on GlassDock Home button in Accessibility.");
            return false;
        }

        private void showHours(Plan plan, int focus, Runnable back) {
            boolean daily = plan.daily(getContext());
            Popup p = panel("Schedule", focus, back);
            p.add("Every day", () -> daily(plan, !daily, back), daily ? '1' : '0');
            String[] hours = new String[24];
            for (int h = 0; h < 24; h++) hours[h] = Plan.clock(getContext(), h);
            for (int i = 0; i < 2; i++) {
                boolean start = i == 0;
                int at = i + 1, now = plan.hour(getContext(), start);
                p.add(start ? "From" : "To", () -> drop(hours, now, hour -> {
                    plan.hour(getContext(), start, hour);
                    if (plan == Plan.SHIFT) HomeService.shift();
                    checkFocus();
                    showHours(plan, at, back);
                }), 'v');
                p.value(hours[now]);
            }
            show(p);
        }

        private void daily(Plan plan, boolean on, Runnable back) {
            if (on && plan == Plan.SHIFT && !HomeService.connected) {
                needHelper();
                return;
            }
            plan.daily(getContext(), on);
            if (plan == Plan.SHIFT) HomeService.shift();
            checkFocus();
            showHours(plan, 0, back);
        }

        // ---- windows ------------------------------------------------------------------------------------------

        private final ControlCenter.Host host = new ControlCenter.Host() {
            @Override
            public boolean isDark() {
                return dark;
            }

            @Override
            public void toggleDark() {
                setLook(dark ? Logic.LIGHT : Logic.DARK);
            }

            @Override
            public void toggle(String name) {
                if (name.equals("Focus")) {
                    Focus.toggle(getContext());
                    checkFocus();
                } else setPlan(Plan.SHIFT, Plan.SHIFT.on(getContext()) ? 0 : 1);
            }

            @Override
            public String network() {
                return !online ? "Offline" : wifiBars < 0 ? "Wired" : wifiBars == 3 ? "Strong signal"
                        : wifiBars == 2 ? "Good signal" : "Weak signal";
            }

            @Override
            public void openTile(String name) {
                HomeView.this.openTile(name);
            }
        };

        /** Opens a window or page by the name it has in Settings and in Control Center. */
        void openTile(String name) {
            if (!loaded || locked) return;
            MacAlert.closeOpen();
            Spotlight.closeOpen();
            dismiss();
            closeBar();
            wake();
            if (Kids.on(prefs) && !Arrays.asList("Recent apps", "Screen saver", "Search", "All apps", "Sleep", "Next desktop",
                    "Time is up", "Lock Screen").contains(name)) {
                showSettings();   // which asks for the PIN
                return;
            }
            if (name.startsWith("page ")) {
                visitTile(name.substring(5));
                return;
            }
            switch (name) {
                case "Mission Control": showMission(Spaces.at(spaces, prefs.getInt("space", 1))); break;
                case "Finder": withMedia(this::showFinder); break;
                case "Send from phone": openPhone(null); break;
                case "Quick Note": quickNote(); break;
                case "Play or pause": case "Next track": case "Mute": case "Night Shift on or off": case "Focus on or off": case "Light or dark":
                    if (!Quick.run(getContext(), name)) notice("Night Shift needs the helper", "Turn on GlassDock Home button in Accessibility.");
                    changed();
                    break;
                case "Lock Screen": lock(); break;
                case "Inputs": showInputs(); break;
                case "Edit controls": new ControlCenter(getContext(), host, () -> frosted).edit().show(); break;
                case "Search": askSearch(); break;
                case "All apps": padOpen = true; break;
                case "Next desktop": goSpace(1, true); break;
                case "Sleep":
                    if (!HomeService.sleepNow()) notice("Sleep timer needs the helper", "Turn on GlassDock Home button in Accessibility.");
                    break;
                case "Time is up": notice("Time is up", "Ask a grown-up for more time."); break;
                case "Control Center": new ControlCenter(getContext(), host, () -> frosted).show(); break;
                case "Recent apps": {
                    forgetStopped();
                    List<App> recent = new ArrayList<>();
                    for (String pkg : opened) for (App a : all) if (a.pkg.equals(pkg)) recent.add(0, a);
                    while (recent.size() > Switcher.MAX) recent.remove(recent.size() - 1);
                    if (recent.isEmpty()) notice("No recent apps", "Apps you open appear here.");
                    else new Switcher(getContext(), dark, () -> frosted, recent, this::launch).show();
                    break;
                }
                case "About this TV":
                    new About(getContext(), dark, () -> frosted,
                            () -> open(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))).show();
                    break;
                case "Notifications": showNoticeCenter(); break;
                case "Settings": showSettings(); break;
                case "Screen saver": open(Saver.start(getContext())); break;
                case "Wi-Fi": open(new Intent(Settings.ACTION_WIFI_SETTINGS)); break;
                case "Bluetooth": openBluetooth(); break;
                case "No helper":
                    notice("Sleep timer needs the helper", "Turn on GlassDock Home button in Accessibility.");
                    break;
            }
        }

        /** Android TV has no fixed page for Bluetooth, so the first one that this TV knows is opened. */
        private void openBluetooth() {
            for (String page : new String[]{Settings.ACTION_BLUETOOTH_SETTINGS,
                    "com.google.android.intent.action.CONNECT_INPUT"}) {
                Intent to = new Intent(page);
                if (to.resolveActivity(getPackageManager()) != null) {
                    open(to);
                    return;
                }
            }
            open(new Intent(Settings.ACTION_SETTINGS));
        }

        /** The page of Settings that belongs to a tile of Control Center. */
        private void visitTile(String tile) {
            switch (tile) {
                case "Dark": showLooks(-1); break;
                case "Night Shift": showShift(-1); break;
                case "Sleep timer": showSleep(-1); break;
                case "Screen saver": showSaver(0); break;
                case "Now Playing": showNotices(); break;
                case "Recent apps": showOpen(); break;
                case "Mission Control": case "Next desktop": showSpaces(-1); break;
                case "Sleep": showLockScreen(0); break;
                case "All apps": case "Finder": case "Send from phone": showDesk(0); break;
                case "Settings": showSettings(); break;
                case "Inputs": case "Search": visit("Menu Bar"); break;
                default: visit(tile);
            }
        }

        private void showNoticeCenter() {
            new NoticeCenter(getContext(), dark, () -> frosted, new NoticeCenter.Host() {
                @Override
                public Bitmap icon(String pkg) {
                    App a = known.get(pkg);
                    return a == null ? null : a.icon;
                }

                @Override
                public void open(android.service.notification.StatusBarNotification n) {
                    App a = known.get(n.getPackageName());
                    unlocked(n.getPackageName(), a == null ? "App lock" : a.label, () -> Notices.open(DockActivity.this, n));
                }

                @Override
                public void allow() {
                    showNotices();
                }

                @Override
                public List<String> widgets() {
                    return noticeWidgets();
                }

                @Override
                public void preview(Canvas c, String id, float x, float y, float size) {
                    sample(c, id, x, y, size);
                }

                @Override
                public void edit() {
                    showNoticeWidgets();
                }
            }).show();
        }

        /** A widget on a pane of its own, with the second hand of the clock. */
        private void sample(Canvas c, String id, float x, float y, float size) {
            drawOne(c, id, x, y, size, 1, true);
            if (id.equals("clock")) drawSecond(c, x + size / 2, y + size / 2, size / 400, 1, paint);
        }

        private List<String> noticeWidgets() {
            List<String> all = Widgets.parse(prefs.getString("notice_widgets", "calendar,weather"));
            return all.size() > NoticeCenter.MAX ? all.subList(0, NoticeCenter.MAX) : all;
        }

        private void showNoticeWidgets() {
            dismiss();
            closeBar();
            new Gallery(getContext(), dark, () -> frosted, new Gallery.Host() {
                @Override
                public void preview(Canvas c, String id, float x, float y, float size) {
                    sample(c, id, x, y, size);
                }

                @Override
                public boolean shown(String id) {
                    return noticeWidgets().contains(id);
                }

                @Override
                public boolean toggle(String id) {
                    List<String> list = new ArrayList<>(noticeWidgets());
                    if (!list.remove(id)) {
                        if (list.size() >= NoticeCenter.MAX) return false;
                        list.add(id);
                    }
                    prefs.edit().putString("notice_widgets", TextUtils.join(",", list)).apply();
                    return true;
                }

                @Override
                public String count() {
                    return Text.t("Notification Center: " + noticeWidgets().size() + " of " + NoticeCenter.MAX);
                }

                @Override
                public void back() {
                    showNoticeCenter();
                }
            }).show();
        }

        /** Notifications and Now Playing need the owner's permission, given on a page of the TV. */
        private void showNotices() {
            Popup p = page("Notifications", 0);
            Intent page = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            if (Notices.granted(getContext())) {
                flip(p, "Banners", "banners", 1, () -> { });
                flip(p, "Badges", "badges", 1, this::loadBadges);
                p.group(null);
                p.add("Notification Center widgets", this::showNoticeWidgets, '\u203a');
                p.add("Show notifications", () -> {
                    dismiss();
                    showNoticeCenter();
                }, '\u203a');
                p.add("Take permission back", () -> leave(page), '\u203a');
            } else p.add("Allow notifications", () -> {
                leave(page);
                notice("Turn on GlassDock in this list", "Nothing is stored or sent anywhere.");
            }, '\u203a');
            if (!Notices.granted(getContext())) p.add("Notification Center widgets", this::showNoticeWidgets, '\u203a');
            show(p);
        }

        private boolean badges = prefs.getInt("badges", 1) == 1;

        private void loadBadges() {
            badges = prefs.getInt("badges", 1) == 1;
            invalidate();
        }

        /** A notification came or went, or another song plays. Only told while the home screen is in front. */
        void noticed(android.service.notification.StatusBarNotification n) {
            if (showing("playing")) {
                stillDirty = true;
                removeCallbacks(song);
                postDelayed(song, 5000);
            }
            Sheet.changed();
            if (n != null && prefs.getInt("banners", 1) == 1 && !locked && !Sheet.isOpen()
                    && (focusNow == null || focusNow.apps.contains(n.getPackageName()))) {
                notice(Notices.title(n), Notices.body(n));
                noticeIcon = known.get(n.getPackageName());
            }
            invalidate();
        }

        private void leave(Intent to) {
            dismiss();
            open(to);
        }

        private void showSleep(int focus) {
            int left = HomeService.sleepLeft();
            section = "General";
            Popup p = panel(left == 0 ? "Sleep timer" : "TV turns off in " + left + " min", Math.max(0, focus),
                    to(section, "Sleep timer"));
            int[] choices = {0, 15, 30, 60, 90};
            for (int i = 0; i < choices.length; i++) {
                int minutes = choices[i], at = i;
                p.add(minutes == 0 ? "Off" : minutes + " minutes", () -> {
                    if (HomeService.sleepAfter(minutes)) showSleep(at);
                    else {
                        dismiss();
                        notice("Sleep timer needs the helper", "Turn on GlassDock Home button in Accessibility.");
                    }
                }, minutes == 0 && left == 0 ? '\u2713' : ' ');
                if (minutes > 0) p.icon("Sleep timer");
            }
            show(p);
        }

        private void showSaver(int focus) {
            section = "Wallpaper";
            Popup p = panel("Screen saver", focus, to(section, "Screen saver"));
            boolean ours = Saver.ours(getContext());
            for (int i = 0; i < Savers.NAMES.length; i++) {
                int style = i;
                Runnable set = () -> {
                    prefs.edit().putInt("saver_style", style).apply();
                    setSaver(true, style);
                };
                p.add(Savers.NAMES[i], i == Savers.PHOTOS ? () -> slides(set) : i == Savers.VIDEOS ? () -> films(set) : set,
                        ours && i == Savers.style(getContext()) ? '\u2713' : ' ');
            }
            p.add("The TV's own", () -> setSaver(false, Savers.NAMES.length), ours ? ' ' : '\u2713');
            p.group(null);
            if (ours) p.add("Start now", () -> leave(Saver.start(getContext())));
            if (ours && Savers.style(getContext()) == Savers.PHOTOS) {
                p.add("Pictures from", () -> showSource(() -> showSaver(Savers.NAMES.length + 2)), '\u203a');
            }
            if (ours && Savers.style(getContext()) == Savers.VIDEOS) {
                p.add("Choose a video in Finder", () -> openTile("Finder"), '\u203a');
                p.icon("Videos");
                if (!prefs.getString("saver_video", "").isEmpty()) p.add("Use the videos folder", () -> {
                    prefs.edit().remove("saver_video").apply();
                    films(() -> showSaver(0));
                });
            }
            show(p);
        }

        /** Goes on only when there is a video to play, else says how to get one. */
        private void films(Runnable then) {
            if (Media.films(getContext()).isEmpty()) notice("No video yet", "Open Finder, hold OK on a video and use it as screen saver.");
            else then.run();
        }

        private void setSaver(boolean ours, int at) {
            if (Saver.use(getContext(), ours)) showSaver(at);
            else {
                dismiss();
                notice("The TV did not allow it", "Run the install script once more to permit it.");
            }
        }

        private void showLanguages() {
            section = "General";
            Popup p = panel("Language", 0, to(section, "Language"));
            String now = prefs.getString("language", "");
            for (int i = 0; i < Text.TAGS.length; i++) {
                String tag = Text.TAGS[i];
                if (tag.equals(now)) p.focus = i;
                p.add(Text.NAMES[i], () -> {
                    prefs.edit().putString("language", tag).commit();
                    Text.load(getContext());
                    now().setTimeInMillis(System.currentTimeMillis());
                    refreshStatus();
                    showLanguages();
                }, tag.equals(now) ? '\u2713' : ' ');
                p.icon("Language");
            }
            show(p);
        }

        private Calendar now() {
            now = Calendar.getInstance();   // the first day of the week belongs to the language
            return now;
        }

        /**
         * The apps opened from here that may still run. Up to Android 13 one press closes them all. From Android 14 on
         * only the system may close another app, so each entry leads to the page with its Force stop button.
         */
        private void showOpen() {
            forgetStopped();
            section = "General";
            Popup p = panel("Apps", 0, to(section, "Apps"));
            p.add("Recent apps", () -> openTile("Recent apps"), '\u203a');
            tv(p, "All apps", "All apps");
            p.group("Open apps");
            boolean direct = Build.VERSION.SDK_INT < 34;
            for (App a : all) {
                if (!opened.contains(a.pkg)) continue;
                p.add(a.label, () -> leave(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", a.pkg, null))), '\u203a');
                p.icon(a);
                if (!direct) p.value("Force stop\u2026");
            }
            p.group(null);
            if (direct && !opened.isEmpty()) p.add("Close all", this::closeAllApps, '!');
            show(p);
        }

        private void closeAllApps() {
            ActivityManager am = getSystemService(ActivityManager.class);
            for (String pkg : opened) am.killBackgroundProcesses(pkg);
            opened.clear();
            arrangeDock();
            dismiss();
            refreshStatus();
            notice("Apps closed", memory);
        }

        /** Drops apps that were force stopped or removed since they were opened. */
        private void forgetStopped() {
            boolean gone = opened.removeIf(pkg -> {
                try {
                    return (getPackageManager().getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_STOPPED) != 0;
                } catch (PackageManager.NameNotFoundException e) {
                    return true;
                }
            });
            if (gone) arrangeDock();
        }

        /** Draws every icon anew in the chosen style; the worker brings in the apps' own one by one. */
        private void redrawIcons() {
            padIcon = Icons.launchpad();
            inputIcon = Icons.inputs();
            gearIcon = Icons.settings();
            findIcon = Icons.finder();
            for (App a : all) {
                a.icon = null;
                a.shownAt = 0;
            }
            loadApps();
            invalidate();
        }

        private void saveWidgets(List<String> list) {
            widgets = list;
            prefs.edit().putString(Spaces.key(KEY_WIDGETS, prefs.getInt("space", 1)), TextUtils.join(",", widgets)).apply();
            stillDirty = true;
            refreshStatus();
        }

        private void moveWidgets() {
            stillDirty = true;
            placeHand();
            invalidate();
        }

        private void addWidget(String id) {
            if (showing(id)) return;
            if (widgets.size() >= Logic.MAX_WIDGETS) {
                notice("No room left", "The screen holds " + Logic.MAX_WIDGETS + " widgets. Remove one first.");
                return;
            }
            saveWidgets(Logic.toggle(widgets, id, Logic.MAX_WIDGETS));
        }

        private Popup panel(String title, int focus, Runnable back) {
            Popup p = new Popup(title);
            p.stays = true;
            p.page = true;
            p.focus = focus;
            p.back = back;
            return p;
        }

        private void showGallery() {
            dismiss();
            closeBar();
            new Gallery(getContext(), dark, () -> frosted, new Gallery.Host() {
                @Override
                public void preview(Canvas c, String id, float x, float y, float size) {
                    sample(c, id, x, y, size);
                }

                @Override
                public boolean shown(String id) {
                    return showing(id);
                }

                @Override
                public boolean toggle(String id) {
                    if (showing(id)) saveWidgets(Stacks.without(widgets, id));
                    else if (widgets.size() >= Logic.MAX_WIDGETS) return false;
                    else {
                        addWidget(id);
                        if (id.equals("photos") && !Photos.allowed(getContext())) withPictures(HomeView.this::newPhotos);
                    }
                    return true;
                }

                @Override
                public String count() {
                    return Text.t("On screen: " + widgets.size() + " of " + Logic.MAX_WIDGETS);
                }

                @Override
                public void back() {
                    to("Desktop & Dock", "Widget gallery").run();
                }
            }).show();
        }

        /** A list of widgets with ticks; OK puts one on the screen or takes it off. */
        private void showChoices(String title, List<String> ids, int focus, Runnable back) {
            Popup p = panel(title, focus, back);
            for (int i = 0; i < ids.size(); i++) {
                int at = i;
                String id = ids.get(i);
                p.add(Widgets.name(id), () -> {
                    if (showing(id)) saveWidgets(Stacks.without(widgets, id));
                    else addWidget(id);
                    showChoices(title, ids, at, back);
                }, showing(id) ? '\u2713' : ' ');
                p.icon(Widgets.group(id));
            }
            show(p);
        }

        private void showPlaced(int focus) {
            Popup p = panel("On screen", Logic.clamp(focus, 0, widgets.size()), to("Desktop & Dock", "On screen"));
            for (int i = 0; i < widgets.size(); i++) {
                int at = i;
                p.add(Widgets.name(widgets.get(i)), () -> showPlacedOne(at, 0), '\u203a');
                p.icon(Widgets.group(widgets.get(i)));
            }
            p.group(null);
            p.add("Back to the first three", () -> {
                saveWidgets(Widgets.parse(DEFAULT_WIDGETS));
                showPlaced(0);
            });
            show(p);
        }

        private void showPlacedOne(int at, int focus) {
            Popup p = panel(Widgets.name(widgets.get(at)), focus, () -> showPlaced(at));
            for (int by : new int[]{-1, 1}) {
                p.add(by < 0 ? "Move left" : "Move right", () -> {
                    int to = at + by;
                    if (to < 0 || to >= widgets.size()) return;
                    List<String> list = new ArrayList<>(widgets);
                    Collections.swap(list, at, to);
                    saveWidgets(list);
                    showPlacedOne(to, by < 0 ? 0 : 1);
                });
            }
            String id = widgets.get(at);
            if (Stacks.is(id)) p.add("Lay side by side", () -> {
                List<String> list = Stacks.apart(widgets, at, Logic.MAX_WIDGETS);
                if (list.equals(widgets)) notice("Nothing changed", "Take a widget off the screen first.");
                else saveWidgets(list);
                showPlaced(at);
            });
            if (widgets.size() > 1) p.add("Stack with", () -> showStack(at), '\u203a');
            p.add("Remove", () -> {
                saveWidgets(Logic.toggle(widgets, widgets.get(at), Logic.MAX_WIDGETS));
                showPlaced(at);
            }, '!');
            show(p);
        }

        /** Puts another place of the screen on top of this one. */
        private void showStack(int at) {
            Popup p = panel("Stack with", 0, () -> showPlacedOne(at, 0));
            for (int i = 0; i < widgets.size(); i++) {
                if (i == at) continue;
                int other = i;
                p.add(Widgets.name(widgets.get(i)), () -> {
                    List<String> list = Stacks.join(widgets, at, other);
                    if (list.size() == widgets.size()) notice("Nothing changed", "A stack holds 6 widgets.");
                    else saveWidgets(list);
                    showPlaced(other < at ? at - 1 : at);
                });
                p.icon(Widgets.group(widgets.get(i)));
            }
            show(p);
        }

        // ---- the Photos widget ---------------------------------------------------------------------------------

        private void showPhotos(int focus) {
            section = "Desktop & Dock";
            Popup p = panel("Photos", focus, to(section, "Photos"));
            p.add("Show on this desktop", () -> {
                if (showing("photos")) saveWidgets(Stacks.without(widgets, "photos"));
                else addWidget("photos");
                showPhotos(0);
            }, showing("photos") ? '1' : '0');
            p.group(null);
            int from = Logic.clamp(prefs.getInt("photos_from", 0), 0, 1);
            String[] names = {"Pictures on this TV", "Wallpapers folder"};
            p.add("Pictures from", () -> drop(names, from, pick -> {
                Runnable set = () -> {
                    prefs.edit().putInt("photos_from", pick).apply();
                    newPhotos();
                    showPhotos(1);
                };
                if (pick == 0) withPictures(set);
                else set.run();
            }), 'v');
            p.value(names[from]);
            choice(p, "Change picture", "slides_every", 1, Photos.EVERY, () -> {
                newPhotos();
                loadWallpaper();
            }, () -> showPhotos(2));
            p.group(null);
            p.add("Send from phone", () -> openTile("Send from phone"), '\u203a');
            show(p);
        }

        // ---- weather ------------------------------------------------------------------------------------------

        private void showWeather(int focus) {
            section = "Desktop & Dock";
            Popup p = panel("Weather", focus, to(section, "Weather"));
            String city = Weather.cityName(getContext());
            p.add("City", this::askCity, '\u203a');
            p.value(city.isEmpty() ? "Choose a city" : city);
            choice(p, "Unit", "weather_unit", 0, new String[]{"\u00b0C", "\u00b0F"}, this::moveWidgets, () -> showWeather(1));
            p.group(null);
            for (String id : new String[]{"weather", "forecast"}) {
                int at = p.labels.size();
                p.add(Widgets.name(id), () -> {
                    if (showing(id)) saveWidgets(Stacks.without(widgets, id));
                    else addWidget(id);
                    showWeather(at);
                }, showing(id) ? '1' : '0');
            }
            show(p);
        }

        private void askCity() {
            dismiss();
            new MacAlert(getContext(), dark, "Weather", "GlassDock asks open-meteo.com for the weather of this city, and sends nothing else.")
                    .icon("Weather").askText("City", "Search", name -> {
                if (name.trim().length() < 2) {
                    showWeather(0);
                    return;
                }
                notice("Searching\u2026", name.trim());
                new Thread(() -> {
                    List<String[]> found = Weather.find(name);
                    post(() -> showCities(found));
                }, "cities").start();
            });
        }

        private void showCities(List<String[]> found) {
            if (!started || isDestroyed()) return;
            if (found == null || found.isEmpty()) {
                notice(found == null ? "No answer" : "No such city", found == null ? "Check the internet connection." : "Try another spelling.");
                return;
            }
            notice = null;
            Popup p = panel("Which one?", 0, () -> showWeather(0));
            for (String[] city : found) {
                p.add(city[0], () -> {
                    prefs.edit().putString("weather_city", city[1]).apply();
                    Weather.hurry(getContext());
                    refreshStatus();
                    showWeather(showing("weather") ? 0 : 2);
                });
                p.icon("Weather");
            }
            show(p);
        }

        // ---- desktops -----------------------------------------------------------------------------------------

        private List<String> savedWidgets() {
            return Widgets.parse(prefs.getString(Spaces.key(KEY_WIDGETS, prefs.getInt("space", 1)), DEFAULT_WIDGETS));
        }

        private String nameOf(Spaces.Space s) {
            return s.name.isEmpty() ? "Desktop " + (Spaces.at(spaces, s.id) + 1) : s.name;
        }

        /** The desktop beside this one; {@code round}: after the last comes the first. */
        private void goSpace(int by, boolean round) {
            int at = Spaces.at(spaces, prefs.getInt("space", 1)), to = at + by;
            if (round) to = Math.floorMod(to, spaces.size());
            if (to < 0 || to >= spaces.size() || to == at) return;
            openSpace(spaces.get(to).id, by);
        }

        private void openSpace(int id, int from) {
            if (id == prefs.getInt("space", 1)) return;
            leaving = still;   // drawn once more while it slides out
            still = null;
            slide = from;
            spaceAt = SystemClock.uptimeMillis();
            prefs.edit().putInt("space", id).apply();
            widgets = savedWidgets();
            refreshStatus();   // also loads the wallpaper
            announceForAccessibility(Text.t(nameOf(spaces.get(Math.max(0, Spaces.at(spaces, id))))));
        }

        /** Dots in the menu bar, and for a moment the name of the desktop just opened. */
        private boolean drawSpaces(Canvas c, long t, float a) {
            if (spaces.size() < 2) return false;
            int at = Spaces.at(spaces, prefs.getInt("space", 1));
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < spaces.size(); i++) {
                paint.setColor(fade(i == at ? barInk : barInk & 0x59FFFFFF, a));
                c.drawCircle(W / 2f + (i - (spaces.size() - 1) / 2f) * 22, 32, 5.5f, paint);
            }
            long age = t - spaceAt;
            if (spaceAt == 0 || age > 1700 || at < 0) return false;
            float in = Math.max(0, Math.min(1, Math.min(age / 200f, (1700 - age) / 300f))) * a;
            String name = fit(nameOf(spaces.get(at)), 30, medium, 500);
            float w = text.measureText(name) + 64;
            rect.set((W - w) / 2, 66, (W + w) / 2, 124);
            glass(c, rect, 29, in, tipTint);
            label(c, name, W / 2f, 105, 30, medium, fade(fg, in), Paint.Align.CENTER);
            return true;
        }

        private void showSpaces(int focus) {
            int now = Spaces.at(spaces, prefs.getInt("space", 1));
            section = "Desktop & Dock";
            Popup p = panel("Desktops", focus < 0 ? now : focus, to(section, "Desktops"));
            for (int i = 0; i < spaces.size(); i++) {
                int at = i;
                p.add(nameOf(spaces.get(i)), () -> showSpace(at, 0), '\u203a');
                p.icon("Desktops");
                if (i == now) p.value("In use");
            }
            p.group(null);
            if (spaces.size() < Spaces.MAX) p.add("Add a desktop", () -> {
                openSpace(addSpace().id, 1);
                showSpace(spaces.size() - 1, 1);
            });
            show(p);
        }

        private void showSpace(int at, int focus) {
            Spaces.Space s = spaces.get(at);
            Popup p = panel(nameOf(s), focus, () -> showSpaces(at));
            p.add("Open", () -> {
                dismiss();
                openSpace(s.id, at < Spaces.at(spaces, prefs.getInt("space", 1)) ? -1 : 1);
            });
            p.add("Rename", () -> renameSpace(s, () -> showSpace(at, 1)));
            // The first one uses the plain settings that everything falls back to, so it stays.
            if (s.id != 1) p.add("Remove", () -> {
                removeSpace(s);
                showSpaces(-1);
            }, '!');
            show(p);
        }

        private void saveSpaces() {
            prefs.edit().putString("spaces", Spaces.format(spaces)).apply();
            invalidate();
        }

        private Spaces.Space addSpace() {
            Spaces.Space s = new Spaces.Space(Spaces.free(spaces), "");
            spaces.add(s);
            prefs.edit().remove(Spaces.key(KEY_WIDGETS, s.id)).remove(Spaces.key(KEY_WALLPAPER, s.id)).apply();
            saveSpaces();
            return s;
        }

        private void removeSpace(Spaces.Space s) {
            if (s.id == prefs.getInt("space", 1)) openSpace(1, -1);
            spaces.remove(s);
            prefs.edit().remove(Spaces.key(KEY_WIDGETS, s.id)).remove(Spaces.key(KEY_WALLPAPER, s.id)).apply();
            saveSpaces();
        }

        private void renameSpace(Spaces.Space s, Runnable then) {
            dismiss();
            new MacAlert(getContext(), dark, "Rename", "Its widgets and wallpaper are its own.").icon("Desktops")
                    .askText("Movies, Music, Kids\u2026", "Done", name -> {
                s.name = name.trim().length() > 30 ? name.trim().substring(0, 30) : name.trim();
                saveSpaces();
                then.run();
            });
        }

        private final java.util.Map<Integer, Bitmap> shots = new java.util.HashMap<>();   // wallpapers of the other desktops

        /** Mission Control: all desktops side by side. */
        private void showMission(int at) {
            Mission m = new Mission(getContext(), () -> frosted, new Mission.Host() {
                @Override
                public int count() {
                    return spaces.size();
                }

                @Override
                public int most() {
                    return Spaces.MAX;
                }

                @Override
                public int current() {
                    return Math.max(0, Spaces.at(spaces, prefs.getInt("space", 1)));
                }

                @Override
                public String name(int i) {
                    return nameOf(spaces.get(i));
                }

                @Override
                public void picture(Canvas c, int i, float x, float y, float w) {
                    int id = spaces.get(i).id;
                    Bitmap b = i == current() ? wallpaper : shots.get(id);
                    Path frame = new Path();
                    frame.addRoundRect(x, y, x + w, y + w * 9 / 16, 26, 26, Path.Direction.CW);
                    c.save();
                    c.clipPath(frame);
                    c.translate(x, y);
                    c.scale(w / W, w / W);
                    if (b == null) c.drawColor(dark ? 0xFF10142A : 0xFFC5E4FB);
                    else {
                        rect.set(0, 0, W, H);
                        icons.setAlpha(255);
                        c.drawBitmap(b, null, rect, icons);
                    }
                    List<String> ids = Widgets.parse(prefs.getString(Spaces.key(KEY_WIDGETS, id), DEFAULT_WIDGETS));
                    for (int k = 0; k < ids.size(); k++) {
                        float[] box = spot(k, ids.size());
                        sample(c, shown(ids.get(k)), box[0], box[1], box[2]);
                    }
                    c.restore();
                }

                @Override
                public void open(int i) {
                    openSpace(spaces.get(i).id, i < current() ? -1 : 1);
                }

                @Override
                public void add() {
                    addSpace();
                    shoot();
                }

                @Override
                public void swap(int i, int j) {
                    Collections.swap(spaces, i, j);
                    saveSpaces();
                }

                @Override
                public void rename(int i) {
                    renameSpace(spaces.get(i), () -> showMission(i));
                }

                @Override
                public boolean removable(int i) {
                    return spaces.get(i).id != 1;
                }

                @Override
                public void remove(int i) {
                    shots.remove(spaces.get(i).id);
                    removeSpace(spaces.get(i));
                    shoot();
                }
            }, at);
            m.setOnDismissListener(d -> shots.clear());
            shoot();
            m.show();
        }

        /** Paints the wallpapers of the desktops that are not in front, one after another, at a third of their size. */
        private void shoot() {
            boolean night = dark;
            for (Spaces.Space s : new ArrayList<>(spaces)) {
                if (shots.containsKey(s.id) || s.id == prefs.getInt("space", 1) || worker.isShutdown()) continue;
                worker.execute(() -> {
                    try {
                        Bitmap full = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
                        Wallpapers.draw(getContext(), new Canvas(full), Wallpapers.choice(getContext(), s.id), night);
                        Bitmap small = Bitmap.createScaledBitmap(full, 640, 360, true);
                        full.recycle();
                        post(() -> {
                            if (!Sheet.isOpen()) return;
                            shots.put(s.id, small);
                            Sheet.changed();
                        });
                    } catch (OutOfMemoryError e) {
                        // That desktop shows a plain colour.
                    }
                });
            }
        }

        // ---- Finder -------------------------------------------------------------------------------------------

        private Finder files;   // kept while the menu of a file is open, so that Back leads to the same place

        private void showFinder() {
            Runnable send = () -> openPhone(() -> openTile("Finder"));
            files = new Finder(getContext(), dark, () -> frosted,
                    (items, at) -> new QuickLook(getContext(), items, at, seen -> files.at(items.get(seen))).show(), this::showFile, send);
            files.show();
        }

        /** What can be done with a picture or video besides looking at it. */
        private void showFile(Media.Item item) {
            Popup p = new Popup(item.name.isEmpty() ? "Without a name" : item.name);
            p.back = this::finderAgain;
            p.add("Quick Look", () -> new QuickLook(getContext(), Collections.singletonList(item), 0, seen -> finderAgain()).show());
            if (item.video) p.add("Use as screen saver", () -> {
                prefs.edit().putString("saver_video", item.uri.toString()).putInt("saver_style", Savers.VIDEOS).apply();
                if (Saver.use(getContext(), true)) notice("Screen saver", item.name);
                else notice("The TV did not allow it", "Run the install script once more to permit it.");
            });
            else p.add("Set as wallpaper", () -> pick(item.uri));
            Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.video ? "video/*" : "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (view.resolveActivity(getPackageManager()) != null) p.add("Open in another app", () -> open(view));
            if (item.folder.equals(Inbox.FOLDER)) p.add("Delete", () -> {   // only what came from the phone
                MacAlert sure = new MacAlert(getContext(), dark, "Delete this file?", "It is removed from the TV and cannot be brought back.").icon("Delete");
                sure.setOnCancelListener(d -> finderAgain());
                sure.ask("Delete", () -> {
                    if (Inbox.remove(getContext(), item.uri)) {
                        newPhotos();
                        finderAgain();
                    } else notice("The TV did not allow it", "Use the TV's own storage settings for this file.");
                });
            }, '!');
            show(p);
        }

        /** The window with the QR code; {@code back} is where it was opened from. */
        private void openPhone(Runnable back) {
            if (!Inbox.allowed(getContext())) {
                granted = () -> openPhone(back);
                requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 4);
                return;
            }
            dismiss();
            new PhoneSheet(getContext(), dark, () -> frosted, new PhoneSheet.Host() {
                @Override
                public void arrived() {
                    newPhotos();
                }

                @Override
                public void wallpaper(File picture) {
                    pick(picture);
                }

                @Override
                public void search(String text) {
                    new Spotlight(getContext(), dark, frosted, HomeView.this::hits).with(text).show();
                }

                @Override
                public void note(String text) {
                    made(Widgets.note(text), "The note is empty.");
                }

                @Override
                public void finder() {
                    openTile("Finder");
                }

                @Override
                public void back() {
                    if (back != null) back.run();
                }
            }).show();
        }

        private void finderAgain() {
            dismiss();
            if (started && !locked && files != null) files.show();
        }

        // ---- the Lock Screen ----------------------------------------------------------------------------------

        // It is a state of this view and nothing more: apps, inputs and the TV's own settings stay out of its reach, and
        // whatever ends GlassDock ends it too. So it can never shut anybody out of the TV.
        private boolean locked, onForgot;

        /** Whether opening takes the PIN. */
        boolean pinned() {
            return prefs.getInt("lock_pin", 0) == 1 && Lock.hasPin(prefs);
        }

        void lock() {
            closeAll();
            notice = null;
            locked = true;
            onForgot = false;
            speak();
        }

        private boolean keyLocked(int code, KeyEvent e) {
            if (isOk(code) || code == KeyEvent.KEYCODE_BACK) {
                if (e.getRepeatCount() == 0) held = false;
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP) {
                onForgot = pinned() && code == KeyEvent.KEYCODE_DPAD_DOWN;
                speak();
                invalidate();
                return true;
            }
            return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MENU
                    || code == KeyEvent.KEYCODE_SEARCH;
        }

        private void unlock() {
            if (pinned() && onForgot) {
                onForgot = false;
                open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            }
            else if (pinned()) askPin("Lock Screen", this::opened);
            else opened();
        }

        private void opened() {
            locked = false;
            Sounds.pop();
            wake();
            speak();
            invalidate();
        }

        private void drawLock(Canvas c) {
            int ink = barInk, soft = barInk & 0xFFFFFF | 0xD9000000;
            label(c, DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEE d MMMM"), now).toString(), W / 2f, 170, 46,
                    medium, soft, Paint.Align.CENTER);
            label(c, DateFormat.format(DateFormat.is24HourFormat(getContext()) ? "H:mm" : "h:mm", now).toString(), W / 2f, 372, 210, bold, ink,
                    Paint.Align.CENTER);   // without am and pm, as on the Mac
            String message = prefs.getString("lock_message", "");
            if (!message.isEmpty()) label(c, fit(message, 32, medium, 1500), W / 2f, 850, 32, medium, 0xFFFFFFFF, Paint.Align.CENTER);
            boolean pin = pinned();
            chip(c, pin ? "Press OK and enter the PIN" : "Press OK to open", pin ? 922 : 960, !onForgot);
            if (pin) chip(c, "Forgot the PIN?", 992, onForgot);
            if (onForgot) {
                rect.set(W / 2f - 620, 756, W / 2f + 620, 898);
                glass(c, rect, 40, 1, popupTint);
                label(c, "OK opens GlassDock in the TV's settings.", W / 2f, 816, 28, medium, fg, Paint.Align.CENTER);
                label(c, "Clear its data there. That removes the PIN, but also GlassDock's settings and wallpapers.", W / 2f, 860, 25, regular, fgDim,
                        Paint.Align.CENTER);
            }
        }

        private void chip(Canvas c, String s, float y, boolean on) {
            fit(s, 28, medium, 900);
            float w = text.measureText(Text.t(s)) + 64;
            rect.set((W - w) / 2, y, (W + w) / 2, y + 58);
            glass(c, rect, 29, on ? 1 : 0.6f, tipTint);
            label(c, s, W / 2f, y + 39, 28, medium, on ? fg : fgDim, Paint.Align.CENTER);
        }

        private void showLockScreen(int focus) {
            Popup p = page("Lock Screen", focus);
            p.about = "A large clock over the wallpaper before the home screen opens.";
            flip(p, "Show after power-on and sleep", "lock_on", 0, () -> { });
            flip(p, "Also after the screen saver", "lock_saver", 1, () -> { });
            p.group(null);
            boolean pin = pinned();
            p.add("Ask for the PIN", () -> {
                Runnable set = () -> {
                    prefs.edit().putInt("lock_pin", pin ? 0 : 1).apply();
                    showLockScreen(2);
                };
                if (Lock.hasPin(prefs)) askPin("Lock Screen", set);
                else newPin("Lock Screen", set);
            }, pin ? '1' : '0');
            p.add("Message", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "Message", "It stands on the Lock Screen. Leave it empty for none.").icon("Message")
                        .askText("If found\u2026", "Done", s -> {
                    prefs.edit().putString("lock_message", s.trim().length() > 80 ? s.trim().substring(0, 80) : s.trim()).apply();
                    showLockScreen(3);
                });
            }, '\u203a');
            p.value(prefs.getString("lock_message", "").isEmpty() ? "None" : prefs.getString("lock_message", ""));
            p.group(null);
            p.add("Lock now", this::lock);
            show(p);
        }

        // ---- buttons of the remote ----------------------------------------------------------------------------

        private final String[] KEYS = {"key_home2", "key_hold", "key_back", "key_play", "key_red", "key_green", "key_yellow", "key_blue",
                "key_red_hold", "key_green_hold", "key_yellow_hold", "key_blue_hold"},
                KEY_NAMES = {"Home twice", "Hold Home", "Hold Back", "Play button", "Red button", "Green button", "Yellow button", "Blue button",
                        "Hold red", "Hold green", "Hold yellow", "Hold blue"},
                DOES = {"Recent apps", "Control Center", "Notifications", "Search", "All apps", "Settings", "Screen saver",
                        "Sleep", "Next desktop", "Mission Control", "Finder", "Lock Screen", "Send from phone", "Quick Note", "Inputs",
                        "Play or pause", "Next track", "Mute", "Night Shift on or off", "Focus on or off", "Light or dark"};

        private Runnable holding;   // what follows if the button stays down
        private String waiting;     // what the button does when it is let go before that

        /** A button that may also be held. Without an action for holding, it acts at once as before. */
        private void pressOrHold(String key, String hold, KeyEvent e) {
            if (e.getRepeatCount() > 0) return;
            letGo();
            if (does(hold).isEmpty()) {
                if (key != null) press(key);
                return;
            }
            waiting = key;
            holding = () -> {
                holding = null;
                waiting = null;
                press(hold);
            };
            postDelayed(holding, 600);
        }

        private void letGo() {
            removeCallbacks(holding);
            holding = null;
            waiting = null;
        }

        /** Look, Focus or Night Shift were changed by a button. */
        void changed() {
            applyLook();
            loadWallpaper();
            checkFocus();
            invalidate();
        }

        /** What a button does: a name out of DOES, an app, a shortcut, or nothing. */
        private String does(String key) {
            return prefs.getString(key, key.equals("key_home2") ? "Recent apps" : key.equals("key_hold") ? "Control Center" : "");
        }

        void press(String key) {
            if (!loaded || locked) return;
            String what = does(key);
            if (what.startsWith("app=")) {
                for (App a : all) if (a.pkg.equals(what.substring(4))) launch(a);
            } else if (what.startsWith("shortcut=")) {
                Shortcut s = Kids.on(prefs) ? null : byId(what);
                if (s != null) run(s);
            } else if (Arrays.asList(DOES).contains(what)) openTile(what);
        }

        private Shortcut byId(String what) {
            String id = what.substring(what.indexOf('=') + 1);
            return id.matches("[0-9]{1,3}") ? Shortcut.find(shortcuts(), Integer.parseInt(id)) : null;
        }

        private String doesName(String what) {
            if (what.startsWith("app=")) {
                App a = known.get(what.substring(4));
                return a == null ? "Nothing" : a.label;
            }
            Shortcut s = what.startsWith("shortcut=") ? byId(what) : null;
            return s != null ? s.name : Arrays.asList(DOES).contains(what) ? Text.t(what) : Text.t("Nothing");
        }

        private void showKeys(int focus) {
            section = "Remote & Keyboard";
            Popup p = panel("Remote shortcuts", focus, to(section, "Remote shortcuts"));
            for (int i = 0; i < KEYS.length; i++) {
                int at = i;
                if (i == 4) p.group("On the home screen");
                if (i == 8) p.group("In every app");
                p.add(KEY_NAMES[i], () -> showKey(at), '\u203a');
                p.value(doesName(does(KEYS[i])));
            }
            show(p);
        }

        private void showKey(int at) {
            Popup p = panel(KEY_NAMES[at], 0, () -> showKeys(at));
            String now = does(KEYS[at]);
            List<String> values = new ArrayList<>(Collections.singletonList(""));
            p.add("Nothing", () -> { });
            for (String s : DOES) {
                values.add(s);
                p.add(s, () -> { });
            }
            for (Shortcut s : shortcuts()) {
                values.add("shortcut=" + s.id);
                p.add(s.name, () -> { });
                p.icon("Shortcuts");
            }
            for (App a : all) {
                values.add("app=" + a.pkg);
                p.add(a.label, () -> { });
                p.icon(a);
            }
            for (int i = 0; i < values.size(); i++) {
                String value = values.get(i);
                if (value.equals(now)) {
                    p.focus = i;
                    p.marks.setCharAt(i, '\u2713');
                }
                p.actions.set(i, () -> {
                    prefs.edit().putString(KEYS[at], value).apply();
                    showKeys(at);
                });
            }
            show(p);
        }

        // ---- shortcuts ----------------------------------------------------------------------------------------

        private List<Shortcut> shortcuts() {
            return Shortcut.parse(prefs.getString("shortcuts", ""));
        }

        private void save(List<Shortcut> list) {
            prefs.edit().putString("shortcuts", Shortcut.format(list)).apply();
        }

        private void showShortcuts(int focus) {
            Popup p = page("Shortcuts", focus);
            List<Shortcut> list = shortcuts();
            for (int i = 0; i < list.size(); i++) {
                int id = list.get(i).id;
                p.add(list.get(i).name, () -> showShortcut(id, 0), '\u203a');
                p.icon("Shortcuts");
            }
            p.group(null);
            if (list.size() < Shortcut.MAX) p.add("New shortcut", this::showNewShortcut, '\u203a');
            show(p);
        }

        private void showNewShortcut() {
            Popup p = panel("New shortcut", 0, () -> showShortcuts(shortcuts().size()));
            p.add("Movie night", () -> addShortcut("Movie night", "focus1", "shift1", "dark"));
            p.add("Good night", () -> addShortcut("Good night", "focus1", "shift1", "sleep=30"));
            p.add("Good morning", () -> addShortcut("Good morning", "focus0", "shift0", "auto"));
            p.add("Start empty", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "New shortcut", "One press, several actions.").icon("Shortcuts")
                        .askText("Name", "Next", name -> {
                    if (name.trim().isEmpty()) notice("Nothing added", "The shortcut needs a name.");
                    else addShortcut(name.trim());
                });
            });
            show(p);
        }

        private void addShortcut(String name, String... steps) {
            List<Shortcut> list = shortcuts();
            Shortcut s = new Shortcut(Shortcut.free(list), Text.t(name), steps);
            list.add(s);
            save(list);
            showShortcut(s.id, 0);
        }

        /** Changes one shortcut in the saved list. */
        private void change(int id, java.util.function.Consumer<Shortcut> how) {
            List<Shortcut> list = shortcuts();
            Shortcut s = Shortcut.find(list, id);
            if (s != null) how.accept(s);
            save(list);
        }

        private void showShortcut(int id, int focus) {
            Shortcut s = Shortcut.find(shortcuts(), id);
            if (s == null) {
                showShortcuts(0);
                return;
            }
            Popup p = panel(s.name, 0, () -> showShortcuts(0));
            p.add("Start now", () -> {
                dismiss();
                run(s);
            });
            for (int i = 0; i < s.steps.size(); i++) {
                int at = i;
                p.add(i + 1 + ". " + stepName(s.steps.get(i)), () -> showStep(id, at), '\u203a');
                p.icon(stepIcon(s.steps.get(i)));
            }
            if (s.steps.size() < Shortcut.STEPS) p.add("Add a step", () -> showSteps(id), '\u203a');
            p.add("Rename", () -> {
                dismiss();
                new MacAlert(getContext(), dark, s.name, "Give the shortcut a name.").icon("Shortcuts").askText("Name", "Done", name -> {
                    if (!name.trim().isEmpty()) change(id, x -> x.name = name.trim());
                    showShortcut(id, 0);
                });
            });
            p.add("Remove", () -> {
                List<Shortcut> list = shortcuts();
                list.removeIf(x -> x.id == id);
                save(list);
                showShortcuts(0);
            }, '!');
            p.focus = Logic.clamp(focus, 0, p.labels.size() - 1);
            show(p);
        }

        private void showStep(int id, int at) {
            Shortcut s = Shortcut.find(shortcuts(), id);
            Popup p = panel(stepName(s.steps.get(at)), 0, () -> showShortcut(id, at + 1));
            if (at > 0) p.add("Move up", () -> {
                change(id, x -> Collections.swap(x.steps, at, at - 1));
                showShortcut(id, at);
            });
            if (at < s.steps.size() - 1) p.add("Move down", () -> {
                change(id, x -> Collections.swap(x.steps, at, at + 1));
                showShortcut(id, at + 2);
            });
            p.add("Remove", () -> {
                change(id, x -> x.steps.remove(at));
                showShortcut(id, at);
            }, '!');
            show(p);
        }

        private String stepName(String step) {
            int plain = Arrays.asList(Shortcut.PLAIN).indexOf(step);
            if (plain >= 0) return Text.t(Shortcut.NAMES[plain]);
            String value = Shortcut.value(step);
            if (step.startsWith("volume=")) return Text.t("Volume " + value + "%");
            if (step.startsWith("sleep=")) return Text.t("Turn off after " + value + " minutes");
            if (step.startsWith("space=")) {
                int at = Spaces.at(spaces, Integer.parseInt(value));
                return at < 0 ? Text.t("Removed desktop") : Text.t(nameOf(spaces.get(at)));
            }
            if (step.startsWith("focus=")) {
                Focus f = Focus.find(Focus.all(getContext()), Integer.parseInt(value));
                return f == null ? Text.t("Removed Focus") : Text.t(f.name);
            }
            App a = known.get(value);
            return a == null ? value : a.label;
        }

        private Object stepIcon(String step) {
            int plain = Arrays.asList(Shortcut.PLAIN).indexOf(step);
            if (plain >= 0) return plain < 2 ? "Focus" : plain < 4 ? "Night Shift" : Shortcut.NAMES[plain];
            if (step.startsWith("app=")) return known.get(Shortcut.value(step));
            if (step.startsWith("focus=")) {
                Focus f = Focus.find(Focus.all(getContext()), Integer.parseInt(Shortcut.value(step)));
                return f == null ? "Focus" : f.icon();
            }
            return step.startsWith("volume=") ? "Sound" : step.startsWith("sleep=") ? "Sleep timer" : "Desktops";
        }

        private void showSteps(int id) {
            Popup p = panel("Add a step", 0, () -> showShortcut(id, 99));
            List<String> steps = new ArrayList<>(Arrays.asList(Shortcut.PLAIN));
            for (Focus f : Focus.all(getContext())) if (f.id != 1) steps.add("focus=" + f.id);
            for (int v : new int[]{0, 5, 10, 15, 20, 30, 40, 50}) steps.add("volume=" + v);
            for (int m : new int[]{15, 30, 60, 90}) steps.add("sleep=" + m);
            if (spaces.size() > 1) for (Spaces.Space s : spaces) steps.add("space=" + s.id);
            for (App a : all) steps.add("app=" + a.pkg);
            for (String step : steps) {
                p.add(stepName(step), () -> {
                    change(id, x -> x.steps.add(step));
                    showShortcut(id, Shortcut.find(shortcuts(), id).steps.size());
                });
                p.icon(stepIcon(step));
            }
            show(p);
        }

        /** Runs the steps in order. An app, the screen saver or switching off leave the home screen, so they come last. */
        private void run(Shortcut s) {
            Runnable last = null;
            for (String step : s.steps) {
                String value = Shortcut.value(step);
                if (step.equals("focus1")) setFocus(1, 1);
                else if (step.equals("focus0")) {
                    Focus.stop(getContext());
                    checkFocus();
                } else if (step.startsWith("focus=")) {
                    if (Focus.find(Focus.all(getContext()), Integer.parseInt(value)) != null) setFocus(Integer.parseInt(value), 1);
                }
                else if (step.equals("shift1") || step.equals("shift0")) setPlan(Plan.SHIFT, step.equals("shift1") ? 1 : 0);
                else if (step.equals("light") || step.equals("dark") || step.equals("auto")) {
                    setLook(step.equals("light") ? Logic.LIGHT : step.equals("dark") ? Logic.DARK : Logic.AUTO);
                } else if (step.equals("saver")) last = () -> openTile("Screen saver");
                else if (step.equals("off")) last = () -> openTile("Sleep");
                else if (step.startsWith("sleep=")) {
                    if (!HomeService.sleepAfter(Integer.parseInt(value))) openTile("No helper");
                } else if (step.startsWith("space=")) {
                    int to = Integer.parseInt(value);
                    if (Spaces.at(spaces, to) >= 0) openSpace(to, 1);
                } else if (step.startsWith("app=")) {
                    for (App a : all) if (a.pkg.equals(value)) last = () -> launch(a);
                } else if (step.startsWith("volume=")) {
                    android.media.AudioManager sound = getSystemService(android.media.AudioManager.class);
                    int music = android.media.AudioManager.STREAM_MUSIC;
                    try {
                        sound.setStreamVolume(music, Math.round(sound.getStreamMaxVolume(music) * Integer.parseInt(value) / 100f), 0);
                    } catch (SecurityException refused) {
                        // Do not disturb forbids it; the other steps still count.
                    }
                }
            }
            if (last != null) last.run();
            else notice(s.name, "Done");
            invalidate();
        }

        // ---- screen time and kids mode ------------------------------------------------------------------------

        private void showScreenTime(int focus) {
            boolean on = Usage.on(getContext());
            Popup p = page("Screen Time", on ? focus : 0);
            p.add("Screen Time", () -> {
                if (!on && !HomeService.connected) {
                    dismiss();
                    notice("Screen Time needs the helper", "Turn on GlassDock Home button in Accessibility.");
                    return;
                }
                prefs.edit().putInt("screen_time", on ? 0 : 1).apply();
                showScreenTime(0);
                if (!on) notice("Screen Time is on", "It counts from now on, and stays on this TV.");
            }, on ? '1' : '0');
            if (on) p.add("Show Screen Time", () -> {
                dismiss();
                new ScreenTime(getContext(), dark, () -> frosted, known::get).show();
            }, '\u203a');
            p.group(null);
            if (!Usage.prefs(getContext()).getAll().isEmpty()) p.add("Delete the history", () -> {
                Usage.prefs(getContext()).edit().clear().apply();
                showScreenTime(0);
                notice("Screen Time", "The history is empty now.");
            }, '!');
            show(p);
        }

        private void openKids() {
            if (Lock.hasPin(prefs)) askPin("Kids mode", () -> showKids(0));
            else newPin("Kids mode", () -> showKids(0));
        }

        /** Reached only with the PIN. */
        private void showKids(int focus) {
            boolean on = Kids.on(prefs);
            Popup p = page("Kids mode", focus);
            if (on) p.back = null;
            p.add(on ? "Turn off Kids mode" : "Turn on Kids mode", () -> {
                boolean none = true;
                for (App a : whole) none &= !Kids.allowed(prefs, a.pkg);
                if (!on && none) {
                    notice("Choose the apps first", "Kids mode shows only those.");
                    showKids(1);
                    return;
                }
                prefs.edit().putInt("kids", on ? 0 : 1).apply();
                closeAll();
                dockFocus = 0;
                opened.clear();
                loadApps();
                if (on) notice("Kids mode is off", "All apps are back.");
                else notice("Kids mode is on", "To leave it, open Settings and enter the PIN.");
            });
            if (on && Kids.left(prefs) != Integer.MAX_VALUE) {
                p.add("15 more minutes", () -> moreTime(15));
                p.add("1 more hour", () -> moreTime(60));
            }
            p.group(null);
            p.add("Allowed apps", () -> showKidsApps(0), '\u203a');
            int limit = p.labels.size();
            choice(p, "Daily limit", "kids_limit", 0, Kids.NAMES, () -> {
                if (!HomeService.connected) notice("The limit needs the helper", "Turn on GlassDock Home button in Accessibility.");
            }, () -> showKids(limit));
            show(p);
        }

        private void moreTime(int minutes) {
            Kids.more(prefs, minutes);
            dismiss();
            notice("More time", Usage.length(Kids.left(prefs)));
        }

        private void showKidsApps(int focus) {
            Popup p = panel("Allowed apps", focus, () -> showKids(1));
            for (int i = 0; i < whole.size(); i++) {
                App a = whole.get(i);
                int at = i;
                p.add(a.label, () -> {
                    Set<String> apps = Kids.apps(prefs);
                    if (!apps.remove(a.pkg)) apps.add(a.pkg);
                    prefs.edit().putStringSet("kids_apps", apps).apply();
                    if (Kids.on(prefs)) loadApps();
                    showKidsApps(at);
                }, Kids.allowed(prefs, a.pkg) ? '1' : '0');
                p.icon(a);
            }
            show(p);
        }

        // ---- backup -------------------------------------------------------------------------------------------

        private void showBackup(int focus) {
            section = "General";
            Popup p = panel("Backup", focus, to(section, "Backup"));
            p.add("Save a backup", () -> {
                String name = Files.save(getContext(), Backup.write(prefs.getAll()), "");
                dismiss();
                if (name == null) notice("The backup was not saved", "The TV has no room for it.");
                else notice("Backup saved", name);
            });
            p.add("Restore a backup", () -> showRestore(0), '\u203a');
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            ResolveInfo r = getPackageManager().resolveActivity(pick, 0);
            if (r != null && !r.activityInfo.packageName.endsWith("stubs")) p.add("Restore from a file", () -> {
                dismiss();
                try {
                    startActivityForResult(pick, 2);
                } catch (RuntimeException e) {
                    notice("Can't open this", "The TV did not let GlassDock open it.");
                }
            });
            show(p);
        }

        private void showRestore(int focus) {
            List<String> names = Files.list(getContext());
            if (names.isEmpty()) {
                notice("No backup yet", "Save one first.");
                return;
            }
            Popup p = panel("Restore a backup", focus, () -> showBackup(1));
            for (int i = 0; i < names.size(); i++) {
                String name = names.get(i);
                int at = i;
                p.add(name, () -> showBackupFile(name, at), '\u203a');
                p.icon("Backup");
            }
            show(p);
        }

        private void showBackupFile(String name, int at) {
            Popup p = panel(name, 0, () -> showRestore(at));
            p.add("Restore", () -> restore(Files.read(getContext(), name)));
            p.add("Remove", () -> {
                Files.remove(getContext(), name);
                dismiss();
                showRestore(0);
            }, '!');
            show(p);
        }

        /** Keeps the present state as a backup first, so that even a mistaken restore can be taken back. */
        void restore(String text) {
            java.util.Map<String, Object> saved = Backup.read(text);
            dismiss();
            if (saved == null || saved.isEmpty()) {
                notice("This is no backup", "Nothing was changed.");
                return;
            }
            Files.save(getContext(), Backup.write(prefs.getAll()), Files.BEFORE);
            SharedPreferences.Editor e = prefs.edit();
            for (String key : prefs.getAll().keySet()) if (Backup.covers(key)) e.remove(key);
            for (java.util.Map.Entry<String, Object> s : saved.entrySet()) {
                if (s.getValue() instanceof Integer) e.putInt(s.getKey(), (Integer) s.getValue());
                else e.putString(s.getKey(), (String) s.getValue());
            }
            List<Spaces.Space> after = Spaces.parse((String) saved.get("spaces"));
            Object space = saved.get("space");
            if (space == null || Spaces.at(after, (Integer) space) < 0) e.putInt("space", after.get(0).id);
            e.commit();
            HomeService.shift();
            recreate();
        }

        private void showMake() {
            section = "Desktop & Dock";
            Popup p = panel("Make your own", 0, to(section, "Make your own"));
            p.add("Note", this::quickNote);
            p.add("Countdown", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "New countdown", "What are you counting to?").icon("Countdown").askText(
                        "Holiday, birthday, match\u2026", "Next", this::askDay);
            });
            p.add("Clock of any city", this::showAreas, '\u203a');
            show(p);
        }

        private void quickNote() {
            dismiss();
            new MacAlert(getContext(), dark, "New note", "It stays on your home screen.").icon("Note").askText(
                    "What should it say?", "Add", text -> made(Widgets.note(text), "The note is empty."));
        }

        private void askDay(String name) {
            if (name.trim().isEmpty()) made(null, "The countdown needs a name.");
            else new MacAlert(getContext(), dark, name.trim(), "Up and Down change it. Press OK when done.")
                    .icon("Countdown").askDay("Add",
                    day -> made(Widgets.countdown(name, day), "That day does not exist."));
        }

        private void showAreas() {
            Popup p = panel("Any city", 0, this::showMake);
            for (String area : new String[]{"Africa", "America", "Asia", "Atlantic", "Australia", "Europe", "Indian",
                    "Pacific"}) {
                p.add(area, () -> {
                    List<String> ids = new ArrayList<>();
                    for (String z : Widgets.zones(area)) ids.add("city:" + z);
                    showChoices(area, ids, 0, this::showAreas);
                });
            }
            show(p);
        }

        private void made(String id, String problem) {
            if (id == null) notice("Nothing added", problem);
            else {
                addWidget(id);
                dismiss();
            }
        }

        private void showInputs() {
            if (Kids.on(prefs)) {
                showSettings();
                return;
            }
            Popup p = new Popup("Inputs");
            TvInputManager tim = getSystemService(TvInputManager.class);
            if (tim != null) {
                List<TvInputInfo> list = new ArrayList<>(tim.getTvInputList());
                Collections.sort(list, (a, b) -> a.getId().compareTo(b.getId()));
                for (TvInputInfo info : list) {
                    if (!info.isPassthroughInput() || info.isHidden(getContext())
                            || info.getParentId() != null) continue;
                    CharSequence custom = info.loadCustomLabel(getContext());
                    String name = custom != null && custom.length() > 0 ? custom.toString()
                            : String.valueOf(info.loadLabel(getContext()));
                    String id = info.getId();
                    p.add(name, () -> open(new Intent(Intent.ACTION_VIEW,
                            TvContract.buildChannelUriForPassthroughInput(id))));
                    p.icon("Input");
                }
            }
            Intent tv = getPackageManager().getLeanbackLaunchIntentForPackage("com.cltv.hybrid");
            if (tv != null) p.add("Live TV", () -> open(tv));
            if (p.labels.isEmpty()) p.add("No inputs found", () -> { });
            show(p);
        }
    }
}
