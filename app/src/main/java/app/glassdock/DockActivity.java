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
        MacAlert.closeOpen();
        Spotlight.closeOpen();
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
        });
    }

    private void saveDock(List<App> dock) {
        List<String> names = new ArrayList<>();
        for (App a : dock) names.add(a.pkg);
        prefs.edit().putString(KEY_DOCK, TextUtils.join(",", names)).apply();
    }

    private boolean open(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Exception e) {
            view.notice("Can't open this", "The TV did not let GlassDock open it.");
            return false;
        }
    }

    private void choosePicture() {
        String need = Build.VERSION.SDK_INT >= 33 ? android.Manifest.permission.READ_MEDIA_IMAGES
                : android.Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(need) == PackageManager.PERMISSION_GRANTED) view.showPictures();
        else requestPermissions(new String[]{need}, 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (results.length == 0) return;   // interrupted, for example by the Home button
        if (results[0] == PackageManager.PERMISSION_GRANTED) view.showPictures();
        else view.notice("No access to pictures", "Allow it in App info to choose one.");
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
            Bitmap out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Path shape = squircle(PAD, PAD, CORE);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x70000000);
            p.setMaskFilter(new BlurMaskFilter(9, BlurMaskFilter.Blur.NORMAL));
            c.save();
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
            p.setShader(new LinearGradient(0, PAD, 0, PAD + CORE, 0x66FFFFFF, 0x0DFFFFFF, Shader.TileMode.CLAMP));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2);
            c.drawPath(shape, p);
            return out;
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

        static Bitmap launchpad() {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int[] colors = {0xFFFF5F57, 0xFFFEBC2E, 0xFF28C840, 0xFF0A84FF, 0xFFBF5AF2, 0xFFFF9F0A,
                    0xFF64D2FF, 0xFFFF375F, 0xFF30D158};
            for (int i = 0; i < 9; i++) {
                float x = 34 + (i % 3) * 42, y = 34 + (i / 3) * 42;
                p.setColor(colors[i]);
                c.drawRoundRect(x, y, x + 32, y + 32, 9, 9, p);
            }
            return tile(core, 0xFFF7F7FA, 0xFFCFD0D8);
        }

        static Bitmap inputs() {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            Path plug = new Path();
            plug.moveTo(34, 66);
            plug.lineTo(150, 66);
            plug.lineTo(150, 98);
            plug.lineTo(128, 122);
            plug.lineTo(56, 122);
            plug.lineTo(34, 98);
            plug.close();
            c.drawPath(plug, p);
            p.setColor(0xFF0A6BE0);
            c.drawRoundRect(54, 82, 130, 94, 5, 5, p);
            return tile(core, 0xFF45A6FF, 0xFF0A5FD6);
        }

        static Bitmap settings() {
            Bitmap core = Bitmap.createBitmap(CORE, CORE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(core);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float m = CORE / 2f;
            p.setColor(0xFFF2F2F5);
            for (int i = 0; i < 12; i++) {
                c.save();
                c.rotate(i * 30, m, m);
                c.drawRoundRect(m - 8, m - 66, m + 8, m - 40, 4, 4, p);
                c.restore();
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(15);
            c.drawCircle(m, m, 46, p);
            p.setStrokeWidth(9);
            for (int i = 0; i < 3; i++) {
                double t = Math.toRadians(i * 120 - 90);
                c.drawLine(m, m, m + 42 * (float) Math.cos(t), m + 42 * (float) Math.sin(t), p);
            }
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(m, m, 13, p);
            return tile(core, 0xFF9A9AA2, 0xFF55555C);
        }
    }

    private static final class Popup {
        final String title;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        final StringBuilder marks = new StringBuilder();
        int focus;
        boolean stays;   // a list of switches: OK flips one and leaves the panel open
        Runnable back;   // where Back leads from a panel inside a panel; null closes it

        Popup(String title) {
            this.title = title;
        }

        void add(String label, Runnable action) {
            add(label, action, ' ');
        }

        /** {@code mark}: a tick for a chosen entry, an arrow for one that leads on, '!' for one that removes. */
        void add(String label, Runnable action, char mark) {
            labels.add(label);
            actions.add(action);
            marks.append(mark);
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
        private static final float ICON = 92, GAP = 16, MAG = 0.72f;
        private static final float BAR_TOP = 922, BAR_BOTTOM = 1050, ICON_BOTTOM = 1032;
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
        private final Bitmap padIcon = Icons.launchpad(), inputIcon = Icons.inputs(), gearIcon = Icons.settings();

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
        private final Set<String> opened = new HashSet<>();

        private int dockFocus = 1, gridFocus;
        private float dockPos = 1, gridScroll, pad, popupIn;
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
            gridFocus = Logic.clamp(gridFocus, 0, Math.max(0, all.size() - 1));
            if (!prefs.contains("welcomed")) post(this::showGuide);
            dockFocus = Math.min(dockFocus, items() - 1);
            invalidate();
        }

        void closeAll() {
            closePad();
            MacAlert.closeOpen();
            Spotlight.closeOpen();
            // Home may close the guide before its window ever had the focus; then no focus change brings it back.
            if (loaded && !prefs.contains("welcomed")) postDelayed(this::showGuide, 500);
            popup = null;
            invalidate();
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
            String choice = Wallpapers.choice(getContext()), kind = choice + night;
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
                Bitmap clear = frost(Bitmap.createScaledBitmap(half, 480, 270, true), 3);
                Bitmap soft = frost(Bitmap.createScaledBitmap(half, 240, 135, true), 7);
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
            Popup p = panel("Wallpaper", focus, () -> showSettings(4));
            p.add("Pictures on this TV", DockActivity.this::choosePicture, '\u203a');
            List<String> ids = new ArrayList<>(), names = new ArrayList<>();
            if (new File(getExternalFilesDir(null), "wallpaper-light.jpg").exists()) {
                ids.add("own");
                names.add("My wallpaper");
            }
            if (new File(getExternalFilesDir(null), "wallpaper-picked.jpg").exists()) {
                ids.add("picked");
                names.add("My picture");
            }
            ids.addAll(java.util.Arrays.asList(Wallpapers.IDS));
            names.addAll(java.util.Arrays.asList(Wallpapers.NAMES));
            String current = Wallpapers.choice(getContext());
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                int at = i + 1;
                p.add(names.get(i), () -> {
                    setWallpaper(id);
                    showWallpapers(at);
                }, id.equals(current) ? '\u2713' : ' ');
            }
            show(p);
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
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        BitmapFactory.decodeStream(in, null, o);
                    }
                    o.inSampleSize = Logic.sample(o.outWidth, o.outHeight, W, H);
                    o.inJustDecodeBounds = false;
                    Bitmap b;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        b = BitmapFactory.decodeStream(in, null, o);
                    }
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
            int maxRow = Math.max(0, (all.size() + COLS - 1) / COLS - ROWS);
            float wantScroll = Math.max(0, Math.min(maxRow, gridFocus / COLS - 1));
            gridScroll = ease(gridScroll, wantScroll, k);
            boolean moving = dockPos != dockFocus || pad != (padOpen ? 1 : 0) || gridScroll != wantScroll
                    || popupIn != (popup != null ? 1 : 0);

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
            boolean over = pad > 0 || popupIn > 0;
            int at = widgets.indexOf("clock");
            if (over && pad < 1 && at >= 0) {
                float[] box = Logic.widget(at, widgets.size());
                drawSecond(c, box[0] + box[2] / 2, box[1] + box[2] / 2, box[2] / 400, 1 - pad, paint);
            }
            if (over != covered) {
                covered = over;
                hand.invalidate();
            }
            if (pad > 0) moving |= drawPad(c, t);
            Popup shown = popup != null ? popup : fading;
            if (popupIn > 0 && shown != null) drawPopup(c, shown);
            else fading = null;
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
            label(c, nameAt(dockFocus), 48, 40, 27, bold, fade(barInk, a), Paint.Align.LEFT);
            float x = W - 48;
            label(c, date + "   " + time, x, 40, 26, medium, fade(barInk, a), Paint.Align.RIGHT);
            x -= text.measureText(date + "   " + time) + 46;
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
                still.setPosition(40, 80, 1880, 850);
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
                float[] at = Logic.widget(i, widgets.size());
                rect.set(at[0], at[1], at[0] + at[2], at[1] + at[2]);
                if (widgets.get(i).equals("clock")) {
                    c.save();
                    c.translate(at[0], at[1]);
                    c.scale(at[2] / 100, at[2] / 100);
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
                } else glass(c, rect, 76 * at[2] / 400, a, widgetTint);
                c.save();
                c.translate(at[0], at[1]);
                c.scale(at[2] / 400, at[2] / 400);
                drawWidget(c, widgets.get(i), a);
                c.restore();
            }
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

        /** Hours, tens and units of minutes as columns of dots, the lowest dot worth one. */
        private void drawBinary(Canvas c, float a) {
            int h = now.get(Calendar.HOUR_OF_DAY), m = now.get(Calendar.MINUTE);
            int[] digits = {h / 10, h % 10, m / 10, m % 10};
            for (int x = 0; x < 4; x++) {
                for (int bit = 0; bit < 4; bit++) {
                    boolean on = (digits[x] >> bit & 1) == 1;
                    paint.setColor(fade(on ? 0xFF0A84FF : track, a));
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
            int i = widgets.indexOf("clock");
            if (i < 0 || getWidth() == 0) {
                hand.setVisibility(GONE);
                return;
            }
            float[] at = Logic.widget(i, widgets.size());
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

        private float scaleAt(int i) {
            float d = i - dockPos;
            return 1 + MAG * (float) Math.exp(-d * d / 1.7f);
        }

        private boolean drawDock(Canvas c, long t) {
            boolean moving = false;
            float drop = pad * 260, a = 1 - pad;
            int n = loaded ? items() : 13;
            float split = 26, width = split - GAP;
            for (int i = 0; i < n; i++) width += ICON * scaleAt(i) + GAP;
            float x = (W - width) / 2f;
            c.save();
            c.translate(0, drop);
            rect.set(x - 22, BAR_TOP, x + width + 22, BAR_BOTTOM);
            glass(c, rect, 46, a, dockTint);
            for (int i = 0; i < n; i++) {
                if (loaded && i == dock.size() + 1) {
                    paint.setColor(fade(fgDim, a * 0.5f));
                    c.drawRect(x + split / 2 - 9, BAR_TOP + 24, x + split / 2 - 7, BAR_BOTTOM - 24, paint);
                    x += split;
                }
                float size = ICON * scaleAt(i), y = ICON_BOTTOM - size;
                if (i == bounce) {
                    float p = (t - bounceAt) / 700f;
                    if (p < 1) {
                        y -= 46 * Math.abs((float) Math.sin(p * 2 * Math.PI)) * (1 - p);
                        moving = true;
                    } else bounce = -1;
                }
                App app = loaded && i > 0 && i <= dock.size() ? dock.get(i - 1) : null;
                Bitmap fixed = !loaded ? null : i == 0 ? padIcon : i == dock.size() + 1 ? inputIcon : gearIcon;
                moving |= drawIcon(c, app, fixed, x, y, size, a, t);
                if (app != null && opened.contains(app.pkg)) {
                    paint.setColor(fade(fg, a));
                    c.drawCircle(x + size / 2, BAR_BOTTOM - 8, 3.5f, paint);
                }
                if (loaded && i == dockFocus) {
                    String s = nameAt(i);
                    text.setTypeface(medium);
                    text.setTextSize(28);
                    float half = text.measureText(s) / 2 + 24, mid = x + size / 2, bottom = ICON_BOTTOM - ICON * (1 + MAG) - 26;
                    scratch.reset();
                    scratch.moveTo(mid - 12, bottom - 1);
                    scratch.lineTo(mid, bottom + 12);
                    scratch.lineTo(mid + 12, bottom - 1);
                    scratch.close();
                    paint.setColor(fade(tipTint, a));
                    c.drawPath(scratch, paint);
                    c.drawRoundRect(mid - half, bottom - 52, mid + half, bottom, 16, 16, paint);
                    label(c, s, mid, bottom - 16, 28, medium, fade(fg, a), Paint.Align.CENTER);
                }
                x += size + GAP;
            }
            c.restore();
            return moving;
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
            paint.setColor(fade(onSearch ? 0xFF0A84FF : dark ? 0x33FFFFFF : 0x8CFFFFFF, pad));
            c.drawRoundRect(rect, 32, 32, paint);
            label(c, "Search", W / 2f, 78, 28, medium, fade(onSearch ? 0xFFFFFFFF : fgDim, pad), Paint.Align.CENTER);
            c.save();
            float zoom = 1.12f - 0.12f * pad;
            c.scale(zoom, zoom, W / 2f, H / 2f);
            c.clipRect(0, GRID_TOP - 24, W, H);
            float left = (W - COLS * CELL_W) / 2f;
            for (int i = 0; i < all.size(); i++) {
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
                moving |= drawIcon(c, all.get(i), null, x + (CELL_W - size) / 2, y + 73 - size / 2, size, pad * seen, t);
                label(c, fit(all.get(i).label, 25, on ? medium : regular, CELL_W - 44), x + CELL_W / 2, y + 180, 25,
                        on ? medium : regular, fade(fg, pad * seen), Paint.Align.CENTER);
            }
            c.restore();
            return moving;
        }

        /** Shows a notification banner under the menu bar for a few seconds. */
        void notice(String title, String text) {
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
            Drawable icon = getResources().getDrawable(R.drawable.icon, null);
            icon.setBounds((int) x + 26, (int) y + 26, (int) x + 98, (int) y + 98);
            icon.draw(c);
            label(c, fit(notice[0], 27, bold, w - 150), x + 120, y + 55, 27, bold, fg, Paint.Align.LEFT);
            label(c, fit(notice[1], 24, regular, w - 150), x + 120, y + 91, 24, regular, fgDim, Paint.Align.LEFT);
            if (in < 1) return true;
            postInvalidateDelayed(4250 - age);
            return false;
        }

        private void drawPopup(Canvas c, Popup p) {
            paint.setColor(fade(0x73000000, popupIn));
            c.drawRect(0, 0, W, H, paint);
            int rows = Math.min(9, p.labels.size()), first = Logic.clamp(p.focus - rows / 2, 0, p.labels.size() - rows);
            float row = 72, w = 620, h = 104 + rows * row + 20;
            c.save();
            float z = 0.94f + 0.06f * popupIn;
            c.scale(z, z, W / 2f, H / 2f);
            float x = (W - w) / 2, y = (H - h) / 2;
            rect.set(x, y, x + w, y + h);
            glass(c, rect, 36, popupIn, popupTint);
            label(c, fit(p.title, 32, medium, w - 80), W / 2f, y + 64, 32, bold, fade(fg, popupIn),
                    Paint.Align.CENTER);
            for (int i = first; i < first + rows; i++) {
                float ry = y + 104 + (i - first) * row;
                if (i == p.focus) {
                    paint.setColor(fade(0xFF0A84FF, popupIn));
                    c.drawRoundRect(x + 18, ry, x + w - 18, ry + row - 6, 20, 20, paint);
                }
                char mark = p.marks.charAt(i);
                int ink = fade(i == p.focus ? 0xFFFFFFFF : mark == '!' ? 0xFFFF453A : fg, popupIn);
                float left = p.marks.indexOf("\u2713") >= 0 ? 74 : 46;   // ticks stand before the names, in their own column
                label(c, fit(p.labels.get(i), 29, regular, w - left - 70), x + left, ry + 43, 29, regular, ink,
                        Paint.Align.LEFT);
                if (mark == '\u2713') label(c, "\u2713", x + 38, ry + 43, 27, medium, ink, Paint.Align.LEFT);
                if (mark == '\u203a') label(c, "\u203a", x + w - 40, ry + 43, 34, regular, ink, Paint.Align.RIGHT);
            }
            c.restore();
        }

        // ---- remote ------------------------------------------------------------------------------------------

        private boolean isOk(int code) {
            return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        }

        @Override
        public boolean onKeyDown(int code, KeyEvent e) {
            if (isOk(code)) {
                if (e.getRepeatCount() == 0) held = false;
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
                    if (popup != null && popup.back != null) popup.back.run();
                    else if (popup != null) dismiss();
                    else closePad();
                    invalidate();
                    return true;
                }
                return super.onKeyDown(code, e);
            }
            if (!loaded) return true;
            if (popup != null) {
                popup.focus = Math.max(0, Math.min(popup.labels.size() - 1, popup.focus + dy));
            } else if (padOpen) {
                int next = Logic.grid(gridFocus, dx, dy, COLS, all.size());
                if (onSearch) {
                    if (dy > 0 && !all.isEmpty()) onSearch = false;
                    else if (dy < 0 && e.getRepeatCount() == 0) closePad();
                } else if (next < 0) onSearch = true;
                else gridFocus = next;
            } else if (dy < 0) {
                if (e.getRepeatCount() == 0) padOpen = true;
            } else if (dy > 0) {
                if (e.getRepeatCount() == 0) askSearch();
            } else {
                dockFocus = Math.max(0, Math.min(items() - 1, dockFocus + dx));
            }
            speak();
            invalidate();
            return true;
        }

        @Override
        public boolean onKeyUp(int code, KeyEvent e) {
            if (!isOk(code)) return super.onKeyUp(code, e);
            if (!held && !e.isCanceled() && loaded) click();
            held = false;
            speak();
            return true;
        }

        private void dismiss() {
            fading = popup;
            popup = null;
            invalidate();
        }

        private void show(Popup p) {
            popup = p;
            invalidate();
        }

        /** The first start: the apps may be listed before the window has the focus, or after. */
        @Override
        public void onWindowFocusChanged(boolean has) {
            super.onWindowFocusChanged(has);
            if (has && loaded && !prefs.contains("welcomed")) post(this::showGuide);
        }

        private void closePad() {
            padOpen = false;
            onSearch = false;
        }

        /** Search over apps, settings, sums and, last, the Play Store. */
        private void askSearch() {
            if (loaded && !Spotlight.isOpen()) new Spotlight(getContext(), dark, frosted, this::hits).show();
        }

        private List<Spotlight.Hit> hits(String text) {
            List<Spotlight.Hit> out = new ArrayList<>();
            String sum = Logic.sum(text);
            if (sum != null) out.add(new Spotlight.Hit(sum, "Calculator", null, null));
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
            for (Popup p : new Popup[]{settingsPanel(0), systemPanel()}) {
                for (int i = 0; i < p.labels.size(); i++) {
                    String name = p.labels.get(i), shown = Text.t(name);
                    int en = Logic.rank(name, text), own = Logic.rank(shown, text);
                    if (rank != (en < 0 ? own : own < 0 ? en : Math.min(en, own))) continue;
                    Runnable action = p.actions.get(i);
                    out.add(new Spotlight.Hit(shown, "Settings", gearIcon, () -> {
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
            if (popup != null) {
                char mark = popup.marks.charAt(popup.focus);
                return Text.t(popup.title) + ". " + Text.t(popup.labels.get(popup.focus))
                        + (mark == '\u2713' ? ", " + Text.t("selected") : "") + ", "
                        + Text.t(popup.focus + 1 + " of " + popup.labels.size());
            }
            if (padOpen) {
                return onSearch ? Text.t("Search") : all.isEmpty() ? "" :
                        all.get(gridFocus).label + ", " + Text.t(gridFocus + 1 + " of " + all.size());
            }
            return Text.t(nameAt(dockFocus)) + ", " + Text.t(dockFocus + 1 + " of " + items());
        }

        private void speak() {
            String now = describe();
            if (now.equals(spoken)) return;
            spoken = now;
            setContentDescription(now);
            announceForAccessibility(now);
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
            if (popup != null) {
                Runnable r = popup.actions.get(popup.focus);
                if (!popup.stays) dismiss();
                r.run();
            } else if (padOpen) {
                if (onSearch) askSearch();
                else if (!all.isEmpty()) launch(all.get(gridFocus));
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

        private void launch(App app) {
            if (open(new Intent(Intent.ACTION_MAIN).setComponent(app.component))) opened.add(app.pkg);
        }

        private void showOptions() {
            if (popup != null || !loaded) return;
            boolean inDock = !padOpen;
            if (inDock && (dockFocus == 0 || dockFocus > dock.size())) return;
            if (!inDock && (onSearch || all.isEmpty())) return;
            App app = inDock ? dock.get(dockFocus - 1) : all.get(gridFocus);
            int at = indexInDock(app);
            Popup p = new Popup(app.label);
            p.add("Open", () -> launch(app));
            if (inDock && at > 0) p.add("Move left", () -> move(at, -1));
            if (inDock && at < dock.size() - 1) p.add("Move right", () -> move(at, 1));
            if (at >= 0) p.add("Remove from Dock", () -> {
                dock.remove(at);
                dockFocus = Math.min(dockFocus, items() - 1);
                saveDock(dock);
            });
            else if (dock.size() < MAX_DOCK) p.add("Add to Dock", () -> {
                dock.add(app);
                saveDock(dock);
            });
            p.add("App info", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", app.pkg, null))));
            Intent page = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + app.pkg));
            if (page.resolveActivity(getPackageManager()) != null) p.add("Show in Play Store", () -> open(page));
            // Android itself asks before anything is removed. Apps that are part of the TV can only be disabled in App info.
            if (removable(app.pkg)) p.add("Uninstall", () -> open(new Intent(Intent.ACTION_DELETE,
                    Uri.fromParts("package", app.pkg, null))), '!');
            show(p);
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
            showSettings(0);
        }

        private void showSettings(int focus) {
            show(settingsPanel(focus));
        }

        private Popup settingsPanel(int focus) {
            Popup p = panel("Settings", focus, null);
            p.add("TV settings", () -> leave(new Intent(Settings.ACTION_SETTINGS)));
            p.add("Wi-Fi", () -> leave(new Intent(Settings.ACTION_WIFI_SETTINGS)));
            p.add("System", this::showSystem, '\u203a');
            p.add("Appearance", this::showLooks, '\u203a');
            p.add("Wallpaper", () -> showWallpapers(0), '\u203a');
            p.add("Widgets", () -> showWidgets(0), '\u203a');
            p.add("Close apps", this::showOpen, '\u203a');
            p.add("Sleep timer", () -> showSleep(-1), '\u203a');
            p.add("Screen saver", () -> showSaver(0), '\u203a');
            p.add("Language", this::showLanguages, '\u203a');
            p.add("Help", this::showGuide);
            return p;
        }

        private void leave(Intent to) {
            dismiss();
            open(to);
        }

        private void showSleep(int focus) {
            int left = HomeService.sleepLeft();
            Popup p = panel(left == 0 ? "Sleep timer" : "TV turns off in " + left + " min", Math.max(0, focus),
                    () -> showSettings(7));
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
            }
            show(p);
        }

        private void showSaver(int focus) {
            Popup p = panel("Screen saver", focus, () -> showSettings(8));
            boolean ours = Saver.ours(getContext());
            p.add("GlassDock clock", () -> setSaver(true, 0), ours ? '\u2713' : ' ');
            p.add("The TV's own", () -> setSaver(false, 1), ours ? ' ' : '\u2713');
            if (ours) p.add("Start now", () -> leave(Saver.start(getContext())));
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
            Popup p = panel("Language", 0, () -> showSettings(9));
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
            }
            show(p);
        }

        private Calendar now() {
            now = Calendar.getInstance();   // the first day of the week belongs to the language
            return now;
        }

        /** The first-start guide; Settings, Help shows it again. */
        private void showGuide() {
            if (!hasWindowFocus() || MacAlert.isOpen() || Spotlight.isOpen()) return;   // it comes when the window gets the focus
            dismiss();
            guide(0);
        }

        private void guide(int page) {
            String[][] pages = {
                    {"Welcome to GlassDock", "Left and Right move along the Dock. OK opens an app."},
                    {"All your apps", "Press Up to see every app. Press Down to search."},
                    {"Make it yours", "Hold OK on an app for its options. Settings in the Dock has widgets, wallpapers and more."}};
            boolean last = page == pages.length, ready = HomeService.connected;
            MacAlert a = !last ? new MacAlert(getContext(), dark, pages[page][0], pages[page][1])
                    : new MacAlert(getContext(), dark, "The Home button", ready
                    ? "All set. Home always brings you back here."
                    : "Turn on GlassDock Home button in Accessibility, and Home will always bring you back here.");
            // Seen means finished, skipped or closed with Back. The Home button closes it too, but then it returns.
            Runnable seen = () -> prefs.edit().putBoolean("welcomed", true).apply();
            a.setOnCancelListener(d -> seen.run());
            if (!last) a.tell("Skip", seen, "Next", () -> guide(page + 1));
            else if (ready) a.tell("Back", () -> guide(page - 1), "Done", seen);
            else a.tell("Later", seen, "Open", () -> {
                seen.run();
                open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            });
        }

        /**
         * The apps opened from here that may still run. Up to Android 13 one press closes them all. From Android 14 on
         * only the system may close another app, so each entry leads to the page with its Force stop button.
         */
        private void showOpen() {
            forgetStopped();
            Popup p = panel("Close apps", 0, () -> showSettings(6));
            boolean direct = Build.VERSION.SDK_INT < 34;
            if (direct && !opened.isEmpty()) p.add("Close all", this::closeAllApps, '!');
            for (App a : all) {
                if (!opened.contains(a.pkg)) continue;
                p.add(direct ? a.label : Text.f("%s: Force stop\u2026", a.label), () -> leave(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.pkg, null))), '\u203a');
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
            Popup p = panel("System", 0, () -> showSettings(2));
            String[][] pages = {{"All apps", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS},
                    {"Picture", Settings.ACTION_DISPLAY_SETTINGS}, {"Sound", Settings.ACTION_SOUND_SETTINGS},
                    {"Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS}, {"Accounts", Settings.ACTION_SYNC_SETTINGS},
                    {"Storage and reset", Settings.ACTION_INTERNAL_STORAGE_SETTINGS},
                    {"Keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS}, {"Language", Settings.ACTION_LOCALE_SETTINGS},
                    {"Date and time", Settings.ACTION_DATE_SETTINGS},
                    {"Accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS},
                    {"Security", Settings.ACTION_SECURITY_SETTINGS},
                    {"System update", "android.settings.SYSTEM_UPDATE_SETTINGS"},
                    {"About this TV", Settings.ACTION_DEVICE_INFO_SETTINGS}};
            for (String[] page : pages) {
                Intent to = new Intent(page[1]);
                ResolveInfo r = getPackageManager().resolveActivity(to, 0);
                if (r == null || !r.activityInfo.exported || r.activityInfo.packageName.endsWith("stubs")) continue;
                p.add(page[0], () -> leave(to));
            }
            if (p.labels.isEmpty()) p.add("TV settings", () -> leave(new Intent(Settings.ACTION_SETTINGS)));
            return p;
        }

        private void showLooks() {
            int look = prefs.getInt(KEY_LOOK, 0);
            Popup p = panel("Appearance", look, () -> showSettings(3));
            String[] names = {"Auto", "Light", "Dark"};
            for (int i = 0; i < 3; i++) {
                int pick = i;
                p.add(names[i], () -> {
                    setLook(pick);
                    showLooks();
                }, i == look ? '\u2713' : ' ');
            }
            show(p);
        }

        private void saveWidgets(List<String> list) {
            widgets = list;
            prefs.edit().putString(KEY_WIDGETS, TextUtils.join(",", widgets)).apply();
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
            Popup p = panel("Widgets", focus, () -> showSettings(5));
            p.add("On screen: " + widgets.size() + " of " + Logic.MAX_WIDGETS, () -> showPlaced(0), '\u203a');
            p.add("Make your own", this::showMake, '\u203a');
            for (int i = 0; i < Widgets.GROUPS.length; i++) {
                int group = i;
                p.add(Widgets.GROUPS[i], () -> showGroup(group, 0), '\u203a');
            }
            show(p);
        }

        private void showGroup(int group, int focus) {
            showChoices(Widgets.GROUPS[group], Widgets.inGroup(group), focus, () -> showWidgets(group + 2));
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
            }
            show(p);
        }

        private void showPlaced(int focus) {
            Popup p = panel("On screen", Logic.clamp(focus, 0, widgets.size()), () -> showWidgets(0));
            for (int i = 0; i < widgets.size(); i++) {
                int at = i;
                p.add(Widgets.name(widgets.get(i)), () -> showPlacedOne(at, 0), '\u203a');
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
            p.add("Remove", () -> {
                saveWidgets(Logic.toggle(widgets, widgets.get(at), Logic.MAX_WIDGETS));
                showPlaced(at);
            }, '!');
            show(p);
        }

        private void showMake() {
            Popup p = panel("Make your own", 0, () -> showWidgets(1));
            p.add("Note", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "New note", "It stays on your home screen.").askText(
                        "What should it say?", "Add", text -> made(Widgets.note(text), "The note is empty."));
            });
            p.add("Countdown", () -> {
                dismiss();
                new MacAlert(getContext(), dark, "New countdown", "What are you counting to?").askText(
                        "Holiday, birthday, match\u2026", "Next", this::askDay);
            });
            p.add("Clock of any city", this::showAreas, '\u203a');
            show(p);
        }

        private void askDay(String name) {
            if (name.trim().isEmpty()) made(null, "The countdown needs a name.");
            else new MacAlert(getContext(), dark, name.trim(), "Up and Down change it. Press OK when done.").askDay("Add",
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
                }
            }
            Intent tv = getPackageManager().getLeanbackLaunchIntentForPackage("com.cltv.hybrid");
            if (tv != null) p.add("Live TV", () -> open(tv));
            if (p.labels.isEmpty()) p.add("No inputs found", () -> { });
            show(p);
        }
    }
}
