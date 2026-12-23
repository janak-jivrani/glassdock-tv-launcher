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
    private static final Set<String> HIDDEN = new HashSet<>(java.util.Arrays.asList("com.cltv.hybrid",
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
        Notices.listener = null;
        MacAlert.closeOpen();
        Spotlight.closeOpen();
        Sheet.closeOpen();
        unregisterReceiver(minute);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        view.removeCallbacks(reload);
        view.removeCallbacks(repair);
        worker.shutdownNow();
        super.onDestroy();
    }

    private static String wanted;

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
        view.openTile(window);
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
        List<String> names = new ArrayList<>();
        for (App a : dock) names.add(a.pkg);
        prefs.edit().putString(KEY_DOCK, TextUtils.join(",", names)).apply();
    }

    private boolean open(Intent intent) {
        return open(intent, null);
    }

    private boolean open(Intent intent, Bundle how) {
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
        if (results[0] == PackageManager.PERMISSION_GRANTED) {
            if (then != null) then.run();
        } else view.notice("No access to pictures", "Allow it in App info to choose one.");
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
        private Bitmap padIcon = Icons.launchpad(), inputIcon = Icons.inputs(), gearIcon = Icons.settings();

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
        private String[] notice;
        private App noticeIcon;
        private String spoken = "";
        private Bitmap frosted;
        private boolean onSearch;
        private long noticeAt;

        private Bitmap wallpaper;
        private String wallpaperKind = "";
        // Colours of the current appearance; applyLook sets them all together.
        private boolean dark = true;
        private int fg, fgDim, track, widgetTint, dockTint, tipTint, popupTint, padTint, edge;
        private List<App> all = new ArrayList<>(), dock = new ArrayList<>();
        private boolean loaded;
        private List<String> widgets = Widgets.parse(prefs.getString(KEY_WIDGETS, DEFAULT_WIDGETS));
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
        private int bounce = -1;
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

        int items() {
            return dock.size() + 3;   // app grid, apps, inputs, settings
        }

        void setApps(List<App> apps, List<App> docked) {
            // Keep icons already drawn, so an install or update never flashes the whole Dock.
            for (App a : apps) for (App old : all) if (old.pkg.equals(a.pkg)) {
                if (a.icon != null) a.shownAt = old.shownAt;
            }
            all = apps;
            dock = docked;
            loaded = true;
            arrange();
            dockFocus = Math.min(dockFocus, items() - 1);
            invalidate();
        }

        void closeAll() {
            closePad();
            MacAlert.closeOpen();
            Spotlight.closeOpen();
            Sheet.closeOpen();
            popup = null;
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
            invalidate();
        }

        private void applyDock() {
            side = Logic.clamp(prefs.getInt("dock_side", BOTTOM), BOTTOM, RIGHT);
            wish = new float[]{0.8f, 1, 1.2f}[Logic.clamp(prefs.getInt("dock_size", 1), 0, 2)];
            mag = new float[]{0, 0.36f, 0.72f}[Logic.clamp(prefs.getInt("dock_zoom", 2), 0, 2)];
            autoHide = prefs.getInt("dock_hide", 0) == 1;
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
            return Logic.widget(i, widgets.size(), side, Logic.clamp(prefs.getInt("widget_place", 0), 0, 8),
                    new float[]{0.6f, 0.8f, 1}[Logic.clamp(prefs.getInt("widget_size", 2), 0, 2)]);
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
            edge = dark ? 0x47FFFFFF : 0xB3FFFFFF;
        }

        void trim() {
            for (App a : all) if (indexInDock(a) < 0) {
                a.icon = null;
                a.shownAt = 0;
            }
            wallpaper = null;
            Wallpapers.forget();
            wallpaperKind = "";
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
            prefs.edit().putString(KEY_WALLPAPER, id).apply();
            wallpaperKind = "";
            loadWallpaper();
        }

        private void showWallpapers(int focus) {
            Popup p = panel("Wallpaper", focus, () -> showSettings("Wallpaper"));
            p.add("Pictures on this TV", DockActivity.this::choosePicture, '\u203a');
            p.add("Slideshow", () -> showSlides(0), Wallpapers.choice(getContext()).equals(Wallpapers.SLIDES) ? '\u2713' : '\u203a');
            List<String> ids = new ArrayList<>(), names = new ArrayList<>();
            if (new File(getExternalFilesDir(null), "wallpaper-light.jpg").exists()) {
                ids.add("own");
                names.add("My wallpaper");
            }
            if (new File(getExternalFilesDir(null), "wallpaper-picked.jpg").exists()) {
                ids.add("picked");
                names.add("My picture");
            }
            List<String> files = Wallpapers.files(getContext());
            for (String place : Wallpapers.sets(files)) {
                ids.add(Wallpapers.SET + place);
                names.add(Text.f("%s: changes with the day", place));
            }
            for (String file : files) {
                if (Wallpapers.isNight(files, file)) continue;
                ids.add(Wallpapers.FILE + file);
                names.add(Wallpapers.title(file));
            }
            if (files.isEmpty()) {   // whoever has a folder of pictures wants those, not the painted ones
                ids.add(Wallpapers.DYNAMIC);
                names.add("Dynamic");
                ids.addAll(java.util.Arrays.asList(Wallpapers.IDS));
                names.addAll(java.util.Arrays.asList(Wallpapers.NAMES));
            }
            String current = Wallpapers.choice(getContext());
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                int at = i + 2;
                p.add(names.get(i), () -> {
                    setWallpaper(id);
                    showWallpapers(at);
                }, id.equals(current) ? '\u2713' : ' ');
                if (id.startsWith(Wallpapers.FILE) || id.startsWith(Wallpapers.SET)) p.icon("My picture");
                else if (!id.equals("own") && !id.equals("picked")) p.icon(Wallpapers.thumb(id, dark));
            }
            show(p);
            if (!files.isEmpty() && !worker.isShutdown()) worker.execute(() -> {   // the small pictures follow
                for (int i = 0; i < ids.size(); i++) {
                    String id = ids.get(i), file = id.startsWith(Wallpapers.FILE) ? id.substring(5)
                            : id.startsWith(Wallpapers.SET) ? Wallpapers.pick(files, id.substring(4), 12) : null;
                    Bitmap b = file == null ? null : Wallpapers.small(getContext(), file);
                    int row = i + 2;
                    if (b != null) post(() -> {
                        p.icons.set(row, b);
                        invalidate();
                    });
                }
            });
        }

        private void showSlides(int focus) {
            Popup p = panel("Slideshow", focus, () -> showWallpapers(1));
            boolean on = Wallpapers.choice(getContext()).equals(Wallpapers.SLIDES);
            p.add(on ? "On" : "Start now", () -> slides(() -> {
                setWallpaper(Wallpapers.SLIDES);
                showSlides(0);
            }), on ? '\u2713' : ' ');
            p.add("Change picture", () -> choose("Change picture", "slides_every", 1, Photos.EVERY, this::loadWallpaper,
                    () -> showSlides(1), "Change picture"), '\u203a');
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

        private void pick(Uri uri) {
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
            float k = 1 - (float) Math.exp(-dt * 15);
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
            if (wallpaper != null) c.drawBitmap(wallpaper, 0, 0, null);
            else c.drawColor(dark ? 0xFF10142A : 0xFFC5E4FB);

            // The sweep crosses the whole screen, so every waiting tile lights up in one pass.
            matrix.setTranslate((t % 1500) / 1500f * (W + 1040) - 780, 0);
            sweep.setLocalMatrix(matrix);

            if (pad < 1) {
                drawMenuBar(c, 1 - pad);
                drawStill(c, 1 - pad);
                moving |= drawDock(c, t);
            }
            // While something covers the widgets the hand is drawn here, beneath it, instead of by its own view.
            boolean over = pad > 0 || popupIn > 0 || barIn > 0;
            int at = widgets.indexOf("clock");
            if (over && pad < 1 && at >= 0) {
                float[] box = spot(at);
                drawSecond(c, box[0] + box[2] / 2, box[1] + box[2] / 2, box[2] / 400, 1 - pad, paint);
            }
            if (over != covered) {
                covered = over;
                hand.invalidate();
            }
            if (pad > 0) moving |= drawPad(c, t);
            Popup shown = popup != null ? popup : fading;
            if (popupIn > 0 && shown != null) moving |= drawPopup(c, shown, k);
            else fading = null;
            if (barIn > 0) drawMenu(c);
            if (notice != null) moving |= drawNotice(c);
            c.restore();
            if (moving || !loaded) postInvalidateOnAnimation();
        }

        private int fade(int color, float a) {
            return (color & 0xFFFFFF) | (Math.round((color >>> 24) * Math.max(0, Math.min(1, a))) << 24);
        }

        private void glass(Canvas c, RectF r, float radius, float a, int tint) {
            if (Build.VERSION.SDK_INT >= 33 && lens != null) {
                lens.setFloatUniform("box", r.centerX(), r.centerY(), r.width() / 2, r.height() / 2);
                lens.setFloatUniform("rad", radius);
                lens.setFloatUniform("a", a);
                lens.setColorUniform("tint", tint);
                lensPaint.setShader(lens);
                c.drawRect(r, lensPaint);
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
            text.setTextSize(size);
            text.setColor(color);
            text.setTextAlign(align);
            c.drawText(s, x, y, text);
        }

        private String fit(String s, float size, Typeface face, float width) {
            s = Text.t(s);
            text.setTypeface(face);
            text.setTextSize(size);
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
            if (Plan.FOCUS.on(getContext())) {
                Glyphs.symbol(c, "Focus", (news > 0 || barAt >= 0 ? barX[4] : x - 94) - 36, 17, 28, fade(barInk, a));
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
                drawOne(c, widgets.get(i), at[0], at[1], at[2], a, false);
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
                case "playing": drawPlaying(c, a); break;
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

        private void drawPlaying(Canvas c, float a) {
            boolean on = Notices.playing() != null;
            Bitmap art = Notices.art();
            c.save();
            scratch.reset();
            scratch.addRoundRect(125, 50, 275, 200, 26, 26, Path.Direction.CW);
            if (on && art != null) {
                c.clipPath(scratch);
                rect.set(125, 50, 275, 200);
                icons.setAlpha(Math.round(255 * a));
                c.drawBitmap(art, null, rect, icons);
            } else Glyphs.draw(c, "Now Playing", 125, 50, 150, fade(0xFFFFFFFF, a));
            c.restore();
            String title = on ? Notices.title() : Notices.allowed() ? "Nothing is playing" : "Now Playing is off";
            String more = on ? Notices.artist() : Notices.allowed() ? "" : "Allow it in Notifications";
            label(c, fit(title, 30, medium, 350), 200, 262, 30, medium, fade(fg, a), Paint.Align.CENTER);
            label(c, fit(more, 25, regular, 350), 200, 302, 25, regular, fade(fgDim, a), Paint.Align.CENTER);
            if (on) Glyphs.symbol(c, Notices.isPlaying() ? "Pause" : "Start now", 178, 322, 44, fade(fg, a));
        }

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
            int i = widgets.indexOf("clock");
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
            if (i == 0) return "Apps";
            if (i <= dock.size()) return dock.get(i - 1).label;
            return i == dock.size() + 1 ? "Inputs" : "Settings";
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
            float s = Logic.dockScale(wish, n, mag, side), split = 26 * s, gap = GAP * s, length = split - gap;
            for (int i = 0; i < n; i++) length += ICON * s * scaleAt(i) + gap;
            float at = (side == BOTTOM ? W / 2f : 574) - length / 2, end = at + length, room = 22 * s, bar = BAR * s;
            float top = side == BOTTOM ? H - EDGE - bar : at - room, left = side == BOTTOM ? at - room
                    : side == LEFT ? EDGE : W - EDGE - bar;
            c.save();
            c.translate(side == LEFT ? -260 * away : side == RIGHT ? 260 * away : 0, side == BOTTOM ? 260 * away : 0);
            rect.set(left, top, side == BOTTOM ? end + room : left + bar, side == BOTTOM ? top + bar : end + room);
            glass(c, rect, 46 * s, a, dockTint);
            for (int i = 0; i < n; i++) {
                if (loaded && i == dock.size() + 1) {
                    paint.setColor(fade(fgDim, a * 0.5f));
                    float mid = at + split / 2 - gap / 2, in = 24 * s;
                    if (side == BOTTOM) c.drawRect(mid - 1, top + in, mid + 1, top + bar - in, paint);
                    else c.drawRect(left + in, mid - 1, left + bar - in, mid + 1, paint);
                    at += split;
                }
                float size = ICON * s * scaleAt(i), up = EDGE + FOOT * s;
                if (i == bounce) {
                    float p = (t - bounceAt) / 700f;
                    if (p < 1) {
                        up += 46 * Math.abs((float) Math.sin(p * 2 * Math.PI)) * (1 - p);
                        moving = true;
                    } else bounce = -1;
                }
                float x = side == BOTTOM ? at : side == LEFT ? up : W - up - size;
                float y = side == BOTTOM ? H - up - size : at, mid = at + size / 2;
                App app = loaded && i > 0 && i <= dock.size() ? dock.get(i - 1) : null;
                Bitmap fixed = !loaded ? null : i == 0 ? padIcon : i == dock.size() + 1 ? inputIcon : gearIcon;
                moving |= drawIcon(c, app, fixed, x, y, size, a, t);
                if (app != null) {
                    place(app, x, y, size);
                    drawBadge(c, Notices.count(app.pkg), x, y, size, a);
                }
                if (app != null && opened.contains(app.pkg)) {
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
            text.setTextSize(28);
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
            label(c, s, x + w / 2, y + 36, 28, medium, fade(fg, a), Paint.Align.CENTER);
        }

        /** A folder: a small pane of glass with up to nine of its apps in it. */
        private boolean drawFolder(Canvas c, Folders.Folder f, float left, float top, float size, float a, long t) {
            scratch.reset();
            matrix.setScale(size / 100f, size / 100f);
            matrix.postTranslate(left, top);
            unit.transform(matrix, scratch);
            paint.setColor(fade(dark ? 0x4DFFFFFF : 0x331C1C1E, a));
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
            float in = Math.min(1, Math.min(age / 260f, (4500 - age) / 260f)), ease = 1 - (1 - in) * (1 - in);
            float w = 560, x = W - 40 - w + (1 - ease) * (w + 60), y = 84;
            rect.set(x, y, x + w, y + 124);
            paint.setColor(dark ? 0xF02A2A2E : 0xF2F4F4F7);
            c.drawRoundRect(rect, 36, 36, paint);
            App from = noticeIcon;
            if (from != null && from.icon != null) drawIcon(c, from, null, x + 28, y + 28, 68, 1, SystemClock.uptimeMillis());
            Drawable icon = from != null && from.icon != null ? new android.graphics.drawable.ColorDrawable(0)
                    : getResources().getDrawable(R.drawable.icon, null);
            icon.setBounds((int) x + 26, (int) y + 26, (int) x + 98, (int) y + 98);
            icon.draw(c);
            label(c, fit(notice[0], 27, bold, w - 150), x + 120, y + 55, 27, bold, fg, Paint.Align.LEFT);
            label(c, fit(notice[1], 24, regular, w - 150), x + 120, y + 91, 24, regular, fgDim, Paint.Align.LEFT);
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
            if (dockFocus > 0 && dockFocus <= dock.size()) app = options(dock.get(dockFocus - 1), true);
            else {
                app = new Popup(nameAt(dockFocus));
                app.add("Open", this::click);
            }
            view.add("Appearance", () -> showLooks(-1));
            view.add("Icon style", this::showIconStyles);
            view.add("Accent colour", this::showAccents);
            view.line();
            view.add("Wallpaper", () -> showWallpapers(0));
            view.add("Widget gallery", this::showGallery);
            view.add("Clock style", () -> showClock(() -> showWidgets(5)));
            view.add("Dock", () -> showDock("Size"));
            go.add("All apps", () -> padOpen = true);
            go.add("Search", this::askSearch);
            go.add("Inputs", this::showInputs);
            go.line();
            for (App a : all) if (a.pkg.equals("com.android.vending")) go.add("Play Store", () -> launch(a));
            bar = new ArrayList<>(java.util.Arrays.asList(own, app, view, go));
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
            else if (menu.title.equals("Date and time")) open(new Intent(Settings.ACTION_DATE_SETTINGS));
            else openTile(menu.title);
        }

        /** The open menu, hanging from its name. */
        private void drawMenu(Canvas c) {
            if (barAt < 0 || barAt >= MENUS) return;
            Popup p = bar.get(barAt);
            float row = 58, w = 300, h = 24;
            text.setTypeface(regular);
            text.setTextSize(27);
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
            boolean hidden = tucked;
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
                if (code == KeyEvent.KEYCODE_MENU) {
                    showOptions();
                    return true;
                }
                // Back closes what is open and otherwise does nothing: this is the home screen.
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    if (barAt >= 0) closeBar();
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
            if (popup != null) {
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
                dockFocus = Math.max(0, Math.min(items() - 1, dockFocus + dx));
            }
            if (speak()) Sounds.tick();
            invalidate();
            return true;
        }

        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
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
            invalidate();
        }

        private void show(Popup p) {
            if (popup == null) {   // it grows from the Dock's icon, or from the middle
                App at = !padOpen && dockFocus > 0 && dockFocus <= dock.size() ? dock.get(dockFocus - 1) : null;
                boolean dockSide = !padOpen && side == BOTTOM;
                fromX = at != null && at.size > 0 ? at.x + at.size / 2 : dockSide && dockFocus > dock.size() ? W * 0.78f : W / 2f;
                fromY = padOpen ? H / 2f : side == BOTTOM ? H : H / 2f;
                popupH = 0;
            }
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
            if (loaded && !Spotlight.isOpen()) new Spotlight(getContext(), dark, frosted, this::hits).show();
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
                addSettings(out, text, rank);
            }
            // The store stays in sight however many apps fit.
            while (out.size() >= Spotlight.ROWS) out.remove(out.size() - 1);
            if (sum == null) {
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
            for (Popup p : new Popup[]{settingsPanel(), systemPanel()}) {
                for (int i = 0; i < p.labels.size(); i++) {
                    String name = p.labels.get(i), shown = Text.t(name);
                    int en = Logic.rank(name, text), own = Logic.rank(shown, text);
                    if (rank != (en < 0 ? own : own < 0 ? en : Math.min(en, own))) continue;
                    Runnable action = p.actions.get(i);
                    out.add(new Spotlight.Hit(shown, "Settings", Glyphs.tile(name), () -> {
                        action.run();
                        invalidate();
                    }));
                }
            }
        }

        // ---- screen readers ----------------------------------------------------------------------------------

        /** What a screen reader should say about the place the remote has moved to. */
        private String describe() {
            if (!loaded) return "GlassDock";
            if (barAt >= 0) {
                Popup menu = bar.get(barAt);
                return Text.t(menu.title) + (barAt >= MENUS ? "" : ". " + Text.t(menu.labels.get(barRow)) + ", "
                        + Text.t(barRow + 1 + " of " + menu.labels.size()));
            }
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
            if (press) click();
            else showOptions();
            speak();
            return true;
        }

        private void click() {
            if (barAt >= 0) {
                clickBar();
                return;
            }
            if (popup != null) {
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
                bounce = dockFocus;
                bounceAt = SystemClock.uptimeMillis();
                if (dockFocus == 0) padOpen = true;
                else if (dockFocus <= dock.size()) launch(dock.get(dockFocus - 1));
                else if (dockFocus == dock.size() + 1) showInputs();
                else showSettings();
            }
            invalidate();
        }

        /** The app's window grows out of its icon. */
        private Bundle grow(App app) {
            float k = getWidth() / (float) W, size = app.size > 0 ? app.size : 160;
            float x = app.size > 0 ? app.x : (W - size) / 2, y = app.size > 0 ? app.y : (H - size) / 2;
            return android.app.ActivityOptions.makeScaleUpAnimation(this, Math.round(x * k), Math.round(y * k),
                    Math.round(size * k), Math.round(size * k)).toBundle();
        }

        private void launch(App app) {
            unlocked(app.pkg, app.label, () -> {
                if (!open(new Intent(Intent.ACTION_MAIN).setComponent(app.component), grow(app))) return;
                opened.remove(app.pkg);   // so that it moves to the end
                opened.add(app.pkg);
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

        private void newPin() {
            String[] first = {null};
            pinPad("App lock", "Choose four digits", pin -> {
                if (first[0] == null) {
                    first[0] = pin;
                    return "Enter them once more";
                }
                if (!first[0].equals(pin)) {
                    first[0] = null;
                    return "Not the same. Choose four digits";
                }
                Lock.setPin(prefs, pin);
                post(() -> showLock(0));
                return null;
            });
        }

        /** Without a PIN it offers to set one; with one, whoever wants to change anything must know it. */
        private void openLock() {
            if (Lock.hasPin(prefs)) askPin("App lock", () -> showLock(0));
            else newPin();
        }

        private void showLock(int focus) {
            Popup p = panel("App lock", focus, () -> showSettings("App lock"));
            for (int i = 0; i < all.size(); i++) {
                App a = all.get(i);
                int at = i;
                p.add(a.label, () -> {
                    Lock.toggle(prefs, a.pkg);
                    showLock(at);
                }, Lock.isLocked(prefs, a.pkg) ? '\u2713' : ' ');
                p.icon(a);
            }
            p.add("Change PIN", this::newPin);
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
                    rename.name = s;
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

        private void showFolderOptions(Folders.Folder f) {
            Popup p = new Popup(f.name);
            p.add("Open", () -> openFolder(f));
            p.add("Rename", () -> askFolder(null, f));
            p.add("Ungroup", () -> {
                folders.remove(f);
                saveFolders();
            });
            show(p);
        }

        private void showOptions() {
            if (popup != null || barAt >= 0 || !loaded) return;
            boolean inDock = !padOpen;
            if (inDock && (dockFocus == 0 || dockFocus > dock.size())) {
                openTile("Control Center");
                return;
            }
            if (!inDock && (onSearch || tiles.isEmpty())) return;
            if (!inDock && tiles.get(gridFocus) instanceof Folders.Folder) {
                showFolderOptions((Folders.Folder) tiles.get(gridFocus));
                return;
            }
            show(options(inDock ? dock.get(dockFocus - 1) : (App) tiles.get(gridFocus), inDock));
        }

        private Popup options(App app, boolean inDock) {
            int at = indexInDock(app);
            Popup p = new Popup(app.label);
            p.add("Open", () -> launch(app));
            if (inDock && at > 0) p.add(side == BOTTOM ? "Move left" : "Move up", () -> move(at, -1));
            if (inDock && at < dock.size() - 1) p.add(side == BOTTOM ? "Move right" : "Move down", () -> move(at, 1));
            if (at >= 0) p.add("Remove from Dock", () -> {
                dock.remove(at);
                dockFocus = Math.min(dockFocus, items() - 1);
                saveDock(dock);
            });
            else if (dock.size() < MAX_DOCK) p.add("Add to Dock", () -> {
                dock.add(app);
                saveDock(dock);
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
            dockFocus += by;
            saveDock(dock);
            invalidate();
        }

        private void showSettings() {
            show(settingsPanel());
        }

        /** Back from a panel: the entry that led there is chosen again. */
        private void showSettings(String from) {
            Popup p = settingsPanel();
            p.focus = Math.max(0, p.labels.indexOf(from));
            show(p);
        }

        private Popup settingsPanel() {
            Popup p = panel("Settings", 0, null);
            p.add("TV settings", () -> leave(new Intent(Settings.ACTION_SETTINGS)));
            p.add("Wi-Fi", () -> leave(new Intent(Settings.ACTION_WIFI_SETTINGS)));
            p.add("System", this::showSystem, '\u203a');
            p.add("Control Center", () -> openTile("Control Center"));
            p.add("Notifications", this::showNotices, '\u203a');
            p.add("Focus", () -> showPlan(Plan.FOCUS, -1), '\u203a');
            p.add("Appearance", () -> showLooks(-1), '\u203a');
            p.add("Night Shift", () -> showPlan(Plan.SHIFT, -1), '\u203a');
            p.add("Wallpaper", () -> showWallpapers(0), '\u203a');
            p.add("Widgets", () -> showWidgets(0), '\u203a');
            p.add("Dock", () -> showDock("Size"), '\u203a');
            p.add("App lock", this::openLock);
            p.add("Interface sounds", () -> choose("Interface sounds", "sounds", 0, new String[]{"Off", "On"}, () -> {
                Sounds.load(getContext(), prefs);
                Sounds.pop();
            }, () -> showSettings("Interface sounds")), '\u203a');
            p.add("Recent apps", () -> openTile("Recent apps"));
            p.add("Close apps", this::showOpen, '\u203a');
            p.add("Sleep timer", () -> showSleep(-1), '\u203a');
            p.add("Screen saver", () -> showSaver(0), '\u203a');
            p.add("Language", this::showLanguages, '\u203a');
            p.add("About this TV", () -> openTile("About this TV"));
            return p;
        }

        /** Focus and Night Shift: on by hand for a while, or every day between two hours. */
        private void showPlan(Plan plan, int focus) {
            String title = plan == Plan.FOCUS ? "Focus" : "Night Shift";
            boolean on = plan.on(getContext());
            int picked = plan.picked(getContext());
            Popup p = panel(title, focus < 0 ? picked : focus, () -> showSettings(title));
            p.add("Off", () -> plan(plan, 0), on ? ' ' : '\u2713');
            p.add("Until I turn it off", () -> plan(plan, 1), picked == 1 ? '\u2713' : ' ');
            p.add("For 1 hour", () -> plan(plan, 2), picked == 2 ? '\u2713' : ' ');
            p.add("Until tomorrow", () -> plan(plan, 3), picked == 3 ? '\u2713' : ' ');
            String times = plan.times(getContext());
            p.add(times.isEmpty() ? "Schedule" : times, () -> showHours(plan, plan.daily(getContext()) ? 1 : 0),
                    on && picked == 0 ? '\u2713' : '\u203a');
            p.icon("Schedule");
            if (plan == Plan.SHIFT) p.add("Warmth", () -> choose("Warmth", "shift_warmth", 1,
                    new String[]{"Less", "Medium", "More"}, HomeService::shift, () -> showPlan(plan, 5)), '\u203a');
            show(p);
        }

        private void plan(Plan plan, int pick) {
            if (setPlan(plan, pick)) showPlan(plan, pick);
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

        private void showHours(Plan plan, int focus) {
            boolean daily = plan.daily(getContext());
            Popup p = panel("Schedule", focus, () -> showPlan(plan, 4));
            p.add("Off", () -> daily(plan, false), daily ? ' ' : '\u2713');
            p.add("On", () -> daily(plan, true), daily ? '\u2713' : ' ');
            for (int i = 0; i < 2; i++) {
                boolean start = i == 0;
                p.add(Text.f(start ? "From: %s" : "To: %s", Plan.clock(getContext(), plan.hour(getContext(), start))),
                        () -> showHour(plan, start), '\u203a');
                p.icon(start ? "From" : "To");
            }
            show(p);
        }

        private void daily(Plan plan, boolean on) {
            if (on && plan == Plan.SHIFT && !HomeService.connected) {
                needHelper();
                return;
            }
            plan.daily(getContext(), on);
            if (plan == Plan.SHIFT) HomeService.shift();
            showHours(plan, on ? 1 : 0);
        }

        private void showHour(Plan plan, boolean start) {
            int now = plan.hour(getContext(), start);
            Popup p = panel(start ? "From" : "To", now, () -> showHours(plan, start ? 2 : 3));
            for (int h = 0; h < 24; h++) {
                int hour = h;
                p.add(Plan.clock(getContext(), h), () -> {
                    plan.hour(getContext(), start, hour);
                    if (plan == Plan.SHIFT) HomeService.shift();
                    showHours(plan, start ? 2 : 3);
                }, h == now ? '\u2713' : ' ');
                p.icon("From");
            }
            show(p);
        }

        /** A list of fixed choices, saved by their number under {@code key}. */
        private void choose(String title, String key, int standard, String[] names, Runnable changed, Runnable back) {
            choose(title, key, standard, names, changed, back, null);
        }

        private void choose(String title, String key, int standard, String[] names, Runnable changed, Runnable back,
                String icon) {
            int now = prefs.getInt(key, standard);
            Popup p = panel(title, now, back);
            for (int i = 0; i < names.length; i++) {
                int pick = i;
                p.add(names[i], () -> {
                    prefs.edit().putInt(key, pick).apply();
                    changed.run();
                    choose(title, key, standard, names, changed, back, icon);
                }, i == now ? '\u2713' : ' ');
                if (icon != null) p.icon(icon);
            }
            show(p);
        }

        private void showDock(String from) {
            Popup p = panel("Dock", 0, () -> showSettings("Dock"));
            p.add("Size", () -> chooseDock("Size", "dock_size", 1, "Small", "Medium", "Large"), '\u203a');
            p.add("Magnification", () -> chooseDock("Magnification", "dock_zoom", 2, "Off", "Small", "Large"), '\u203a');
            p.add("Position", () -> chooseDock("Position", "dock_side", BOTTOM, "Bottom", "Left", "Right"), '\u203a');
            p.add("Hide automatically", () -> chooseDock("Hide automatically", "dock_hide", 0, "Off", "On"), '\u203a');
            p.focus = Math.max(0, p.labels.indexOf(from));
            show(p);
        }

        private void chooseDock(String title, String key, int standard, String... names) {
            choose(title, key, standard, names, this::applyDock, () -> showDock(title));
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
            public void toggle(Plan plan) {
                setPlan(plan, plan.on(getContext()) ? 0 : 1);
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
            if (!loaded) return;
            MacAlert.closeOpen();
            Spotlight.closeOpen();
            dismiss();
            closeBar();
            wake();
            switch (name) {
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
                case "Notifications":
                    if (Notices.allowed()) showNoticeCenter();
                    else showNotices();
                    break;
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

        private void showNoticeCenter() {
            new NoticeCenter(getContext(), dark, () -> frosted, pkg -> {
                App a = known.get(pkg);
                return a == null ? null : a.icon;
            }, n -> {
                App a = known.get(n.getPackageName());
                unlocked(n.getPackageName(), a == null ? "App lock" : a.label, () -> Notices.open(DockActivity.this, n));
            }).show();
        }

        /** Notifications and Now Playing need the owner's permission, given on a page of the TV. */
        private void showNotices() {
            Popup p = panel("Notifications", 0, () -> showSettings("Notifications"));
            Intent page = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            if (Notices.granted(getContext())) {
                p.add("Show notifications", () -> {
                    dismiss();
                    showNoticeCenter();
                });
                p.add("Banners", () -> choose("Banners", "banners", 1, new String[]{"Off", "On"}, () -> { },
                        this::showNotices), '\u203a');
                p.add("Badges", () -> choose("Badges", "badges", 1, new String[]{"Off", "On"}, this::loadBadges,
                        this::showNotices), '\u203a');
                p.add("Take permission back", () -> leave(page));
            } else p.add("Allow notifications", () -> {
                leave(page);
                notice("Turn on GlassDock in this list", "Nothing is stored or sent anywhere.");
            });
            show(p);
        }

        private boolean badges = prefs.getInt("badges", 1) == 1;

        private void loadBadges() {
            badges = prefs.getInt("badges", 1) == 1;
            invalidate();
        }

        /** A notification came or went, or another song plays. Only told while the home screen is in front. */
        void noticed(android.service.notification.StatusBarNotification n) {
            if (widgets.contains("playing")) stillDirty = true;
            Sheet.changed();
            if (n != null && prefs.getInt("banners", 1) == 1 && !Plan.FOCUS.on(getContext()) && !Sheet.isOpen()) {
                notice(Notices.title(n), Notices.body(n));
                noticeIcon = known.get(n.getPackageName());
            }
            invalidate();
        }

        private void showAccents() {
            int now = prefs.getInt("accent", 0);
            Popup p = panel("Accent colour", now, () -> showLooks(3));
            for (int i = 0; i < Look.NAMES.length; i++) {
                int pick = i;
                p.add(Look.NAMES[i], () -> {
                    prefs.edit().putInt("accent", pick).apply();
                    Look.load(prefs);
                    stillDirty = true;
                    if (Look.icons == IconStyle.TINTED) redrawIcons();
                    showAccents();
                }, i == now ? '\u2713' : ' ');
                Bitmap dot = Bitmap.createBitmap(46, 46, Bitmap.Config.ARGB_8888);
                Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
                ink.setColor(Look.COLOURS[i]);
                Canvas on = new Canvas(dot);
                on.drawCircle(23, 23, 17, ink);
                ink.setStyle(Paint.Style.STROKE);   // seen when the chosen row has the same colour
                ink.setStrokeWidth(3);
                ink.setColor(0xFFFFFFFF);
                on.drawCircle(23, 23, 18, ink);
                p.icon(dot);
            }
            show(p);
        }

        private void leave(Intent to) {
            dismiss();
            open(to);
        }

        private void showSleep(int focus) {
            int left = HomeService.sleepLeft();
            Popup p = panel(left == 0 ? "Sleep timer" : "TV turns off in " + left + " min", Math.max(0, focus),
                    () -> showSettings("Sleep timer"));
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
            Popup p = panel("Screen saver", focus, () -> showSettings("Screen saver"));
            boolean ours = Saver.ours(getContext());
            for (int i = 0; i < Savers.NAMES.length; i++) {
                int style = i;
                Runnable set = () -> {
                    prefs.edit().putInt("saver_style", style).apply();
                    setSaver(true, style);
                };
                p.add(Savers.NAMES[i], i == Savers.PHOTOS ? () -> slides(set) : set,
                        ours && i == Savers.style(getContext()) ? '\u2713' : ' ');
            }
            p.add("The TV's own", () -> setSaver(false, 4), ours ? ' ' : '\u2713');
            if (ours) p.add("Start now", () -> leave(Saver.start(getContext())));
            if (ours && Savers.style(getContext()) == Savers.PHOTOS) {
                p.add("Pictures from", () -> showSource(() -> showSaver(6)), '\u203a');
            }
            show(p);
        }

        private void setSaver(boolean ours, int at) {
            if (Saver.use(getContext(), ours)) showSaver(at);
            else {
                dismiss();
                notice("The TV did not allow it", "Run the install script once more to permit it.");
            }
        }

        private void showLanguages() {
            Popup p = panel("Language", 0, () -> showSettings("Language"));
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
            Popup p = panel("Close apps", 0, () -> showSettings("Close apps"));
            boolean direct = Build.VERSION.SDK_INT < 34;
            if (direct && !opened.isEmpty()) p.add("Close all", this::closeAllApps, '!');
            for (App a : all) {
                if (!opened.contains(a.pkg)) continue;
                p.add(direct ? a.label : Text.f("%s: Force stop\u2026", a.label), () -> leave(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.pkg, null))), '\u203a');
                p.icon(a);
            }
            if (p.labels.isEmpty()) {
                dismiss();
                notice("No open apps", "Nothing opened from GlassDock is running.");
            } else show(p);
        }

        private void closeAllApps() {
            ActivityManager am = getSystemService(ActivityManager.class);
            for (String pkg : opened) am.killBackgroundProcesses(pkg);
            opened.clear();
            dismiss();
            refreshStatus();
            notice("Apps closed", memory);
        }

        /** Drops apps that were force stopped or removed since they were opened. */
        private void forgetStopped() {
            opened.removeIf(pkg -> {
                try {
                    return (getPackageManager().getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_STOPPED) != 0;
                } catch (PackageManager.NameNotFoundException e) {
                    return true;
                }
            });
        }

        /** The TV's own settings pages. TVs differ, so only the pages this one has are listed. */
        private void showSystem() {
            show(systemPanel());
        }

        private Popup systemPanel() {
            Popup p = panel("System", 0, () -> showSettings("System"));
            String[][] pages = {{"All apps", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS},
                    {"Picture", Settings.ACTION_DISPLAY_SETTINGS}, {"Sound", Settings.ACTION_SOUND_SETTINGS},
                    {"Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS}, {"Accounts", Settings.ACTION_SYNC_SETTINGS},
                    {"Storage and reset", Settings.ACTION_INTERNAL_STORAGE_SETTINGS},
                    {"Keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS}, {"Language", Settings.ACTION_LOCALE_SETTINGS},
                    {"Date and time", Settings.ACTION_DATE_SETTINGS},
                    {"Accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS},
                    {"Security", Settings.ACTION_SECURITY_SETTINGS},
                    {"System update", "android.settings.SYSTEM_UPDATE_SETTINGS"},
                    {"Device details", Settings.ACTION_DEVICE_INFO_SETTINGS}};
            for (String[] page : pages) {
                Intent to = new Intent(page[1]);
                ResolveInfo r = getPackageManager().resolveActivity(to, 0);
                if (r == null || !r.activityInfo.exported || r.activityInfo.packageName.endsWith("stubs")) continue;
                p.add(page[0], () -> leave(to));
            }
            if (p.labels.isEmpty()) p.add("TV settings", () -> leave(new Intent(Settings.ACTION_SETTINGS)));
            return p;
        }

        private void showLooks(int focus) {
            int look = prefs.getInt(KEY_LOOK, 0);
            Popup p = panel("Appearance", focus < 0 ? look : focus, () -> showSettings("Appearance"));
            String[] names = {"Auto", "Light", "Dark"};
            for (int i = 0; i < 3; i++) {
                int pick = i;
                p.add(names[i], () -> {
                    setLook(pick);
                    showLooks(-1);
                }, i == look ? '\u2713' : ' ');
            }
            p.add("Accent colour", this::showAccents, '\u203a');
            p.add("Icon style", this::showIconStyles, '\u203a');
            show(p);
        }

        private void showIconStyles() {
            Popup p = panel("Icon style", Look.icons, () -> showLooks(4));
            for (int i = 0; i < IconStyle.NAMES.length; i++) {
                int pick = i;
                p.add(IconStyle.NAMES[i], () -> {
                    prefs.edit().putInt("icon_style", pick).apply();
                    Look.load(prefs);
                    redrawIcons();
                    showIconStyles();
                }, i == Look.icons ? '\u2713' : ' ');
                p.icon(Icons.settings(i));
            }
            show(p);
        }

        /** Draws every icon anew in the chosen style; the worker brings in the apps' own one by one. */
        private void redrawIcons() {
            padIcon = Icons.launchpad();
            inputIcon = Icons.inputs();
            gearIcon = Icons.settings();
            for (App a : all) {
                a.icon = null;
                a.shownAt = 0;
            }
            loadApps();
            invalidate();
        }

        private void saveWidgets(List<String> list) {
            widgets = list;
            prefs.edit().putString(KEY_WIDGETS, TextUtils.join(",", widgets)).apply();
            stillDirty = true;
            placeHand();
            invalidate();
        }

        private void moveWidgets() {
            stillDirty = true;
            placeHand();
            invalidate();
        }

        private void addWidget(String id) {
            if (widgets.contains(id)) return;
            if (widgets.size() >= Logic.MAX_WIDGETS) {
                notice("No room left", "The screen holds " + Logic.MAX_WIDGETS + " widgets. Remove one first.");
                return;
            }
            saveWidgets(Logic.toggle(widgets, id, Logic.MAX_WIDGETS));
        }

        private Popup panel(String title, int focus, Runnable back) {
            Popup p = new Popup(title);
            p.stays = true;
            p.focus = focus;
            p.back = back;
            return p;
        }

        private void showWidgets(int focus) {
            Popup p = panel("Widgets", focus, () -> showSettings("Widgets"));
            p.add("On screen: " + widgets.size() + " of " + Logic.MAX_WIDGETS, () -> showPlaced(0), '\u203a');
            p.icon("On screen");
            p.add("Widget gallery", this::showGallery, '\u203a');
            p.add("Make your own", this::showMake, '\u203a');
            p.add("Placement", () -> choose("Placement", "widget_place", 0, new String[]{"Centre", "Top left", "Top",
                    "Top right", "Right", "Bottom right", "Bottom", "Bottom left", "Left"}, this::moveWidgets,
                    () -> showWidgets(3)), '\u203a');
            p.add("Size", () -> choose("Size", "widget_size", 2, new String[]{"Small", "Medium", "Large"},
                    this::moveWidgets, () -> showWidgets(4)), '\u203a');
            p.add("Clock style", () -> showClock(() -> showWidgets(5)), '\u203a');
            show(p);
        }

        private void showGallery() {
            dismiss();
            closeBar();
            new Gallery(getContext(), dark, () -> frosted, new Gallery.Host() {
                @Override
                public void preview(Canvas c, String id, float x, float y, float size) {
                    drawOne(c, id, x, y, size, 1, true);
                    if (id.equals("clock")) drawSecond(c, x + size / 2, y + size / 2, size / 400, 1, paint);
                }

                @Override
                public boolean shown(String id) {
                    return widgets.contains(id);
                }

                @Override
                public boolean toggle(String id) {
                    if (!widgets.contains(id) && widgets.size() >= Logic.MAX_WIDGETS) return false;
                    saveWidgets(Logic.toggle(widgets, id, Logic.MAX_WIDGETS));
                    return true;
                }

                @Override
                public String count() {
                    return Text.t("On screen: " + widgets.size() + " of " + Logic.MAX_WIDGETS);
                }

                @Override
                public void back() {
                    showWidgets(1);
                }
            }).show();
        }

        private void showClock(Runnable back) {
            int now = Widgets.clockStyle(widgets);
            Popup p = panel("Clock style", Math.max(now, 0), back);
            String[] styles = {"Analog", "Digital", "Both"};
            for (int i = 0; i < styles.length; i++) {
                int style = i;
                p.add(styles[i], () -> {
                    List<String> list = Widgets.withClock(widgets, style);
                    if (list.size() > Logic.MAX_WIDGETS) {
                        notice("Nothing added", "Take a widget off the screen first.");
                        return;
                    }
                    saveWidgets(list);
                    showClock(back);
                }, i == now ? '\u2713' : ' ');
                p.icon(styles[i]);
            }
            show(p);
        }

        /** A list of widgets with ticks; OK puts one on the screen or takes it off. */
        private void showChoices(String title, List<String> ids, int focus, Runnable back) {
            Popup p = panel(title, focus, back);
            for (int i = 0; i < ids.size(); i++) {
                int at = i;
                String id = ids.get(i);
                p.add(Widgets.name(id), () -> {
                    if (widgets.contains(id)) saveWidgets(Logic.toggle(widgets, id, Logic.MAX_WIDGETS));
                    else addWidget(id);
                    showChoices(title, ids, at, back);
                }, widgets.contains(id) ? '\u2713' : ' ');
                p.icon(Widgets.group(id));
            }
            show(p);
        }

        private void showPlaced(int focus) {
            Popup p = panel("On screen", Logic.clamp(focus, 0, widgets.size()), () -> showWidgets(0));
            for (int i = 0; i < widgets.size(); i++) {
                int at = i;
                p.add(Widgets.name(widgets.get(i)), () -> showPlacedOne(at, 0), '\u203a');
                p.icon(Widgets.group(widgets.get(i)));
            }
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
            if (id.equals("clock") || id.equals("time"))
                p.add("Clock style", () -> showClock(() -> showPlaced(at)), '\u203a');
            p.add("Remove", () -> {
                saveWidgets(Logic.toggle(widgets, widgets.get(at), Logic.MAX_WIDGETS));
                showPlaced(at);
            }, '!');
            show(p);
        }

        private void showMake() {
            Popup p = panel("Make your own", 0, () -> showWidgets(2));
            p.add("Note", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "New note", "It stays on your home screen.").icon("Note").askText(
                        "What should it say?", "Add", text -> made(Widgets.note(text), "The note is empty."));
            });
            p.add("Countdown", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "New countdown", "What are you counting to?").icon("Countdown").askText(
                        "Holiday, birthday, match\u2026", "Next", this::askDay);
            });
            p.add("Clock of any city", this::showAreas, '\u203a');
            show(p);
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
