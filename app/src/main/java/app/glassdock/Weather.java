package app.glassdock;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The only part of GlassDock that uses the internet. It asks Open-Meteo for the weather of the city the owner chose,
 * and only while a weather widget is on the screen. Nothing but the place, rounded to about a kilometre, is sent.
 */
final class Weather {
    private static final long FRESH = 30 * 60_000, AGAIN = 5 * 60_000, STALE = 6 * 3_600_000;
    static final int DAYS = 5;

    final double temp;
    final int code;
    final boolean day;
    final double[] high, low;
    final int[] codes;
    final String[] dates;

    private static volatile Weather now;
    private static volatile String nowFor = "";
    private static volatile long tried;
    private static volatile boolean busy;

    private Weather(JSONObject all) throws JSONException {
        JSONObject cur = all.getJSONObject("current"), daily = all.getJSONObject("daily");
        temp = cur.getDouble("temperature_2m");
        code = cur.getInt("weather_code");
        day = cur.optInt("is_day", 1) == 1;
        JSONArray t = daily.getJSONArray("time"), c = daily.getJSONArray("weather_code"),
                h = daily.getJSONArray("temperature_2m_max"), l = daily.getJSONArray("temperature_2m_min");
        int n = Math.min(DAYS, t.length());
        high = new double[n];
        low = new double[n];
        codes = new int[n];
        dates = new String[n];
        for (int i = 0; i < n; i++) {
            high[i] = h.getDouble(i);
            low[i] = l.getDouble(i);
            codes[i] = c.getInt(i);
            dates[i] = t.getString(i);
        }
    }

    static boolean is(String id) {
        return id.equals("weather") || id.equals("forecast");
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("dock_home", Context.MODE_PRIVATE);
    }

    /** The saved place as {latitude, longitude, name}, or null. */
    static String[] city(String saved) {
        String[] p = saved == null ? new String[0] : saved.split(";", 3);
        return p.length == 3 && p[0].matches("-?[0-9]{1,2}\\.[0-9]{2}") && p[1].matches("-?[0-9]{1,3}\\.[0-9]{2}")
                && !p[2].trim().isEmpty() ? p : null;
    }

    static String cityName(Context c) {
        String[] city = city(prefs(c).getString("weather_city", ""));
        return city == null ? "" : city[2];
    }

    /** The latest weather, or null before the first answer, without a city, or when the last answer is hours old. */
    static Weather now(Context c) {
        String city = prefs(c).getString("weather_city", "");
        if (city(city) == null) return null;
        SharedPreferences p = c.getSharedPreferences("weather", Context.MODE_PRIVATE);
        long age = System.currentTimeMillis() - p.getLong("at", 0);
        if (age < 0 || age > STALE || !p.getString("city", "").equals(city)) return null;
        if (now == null || !nowFor.equals(city)) {
            try {
                now = new Weather(new JSONObject(p.getString("data", "")));
                nowFor = city;
            } catch (JSONException none) {
                return null;
            }
        }
        return now;
    }

    /** Forgets when it last asked, so that the next look asks at once. */
    static void hurry(Context c) {
        tried = 0;
        c.getSharedPreferences("weather", Context.MODE_PRIVATE).edit().remove("at").apply();
    }

    /** Asks for the weather when the last answer is half an hour old. {@code done} runs on another thread. */
    static void refresh(Context context, Runnable done) {
        Context c = context.getApplicationContext();
        String saved = prefs(c).getString("weather_city", "");
        String[] city = city(saved);
        SharedPreferences p = c.getSharedPreferences("weather", Context.MODE_PRIVATE);
        long age = System.currentTimeMillis() - p.getLong("at", 0), clock = SystemClock.elapsedRealtime();
        boolean same = p.getString("city", "").equals(saved);
        if (city == null || busy || same && (age >= 0 && age < FRESH || tried != 0 && clock - tried < AGAIN)) return;
        busy = true;
        tried = clock;
        new Thread(() -> {
            try {
                String text = get("https://api.open-meteo.com/v1/forecast?latitude=" + city[0] + "&longitude=" + city[1]
                        + "&current=temperature_2m,weather_code,is_day&daily=weather_code,temperature_2m_max,"
                        + "temperature_2m_min&timezone=auto&forecast_days=" + DAYS);
                Weather w = new Weather(new JSONObject(text));
                p.edit().putString("city", saved).putString("data", text).putLong("at", System.currentTimeMillis()).apply();
                now = w;
                nowFor = saved;
                done.run();
            } catch (IOException | JSONException | RuntimeException later) {
                // Offline or a strange answer: what is shown stays, and the next minute after a pause tries again.
            } finally {
                busy = false;
            }
        }, "weather").start();
    }

    /** Places with this name as {shown, saved}; blocks, so call it off the main thread. Null when it cannot ask. */
    static List<String[]> find(String name) {
        try {
            JSONArray hits = new JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?count=8&name="
                    + Uri.encode(name.trim()))).optJSONArray("results");
            List<String[]> out = new ArrayList<>();
            for (int i = 0; hits != null && i < hits.length(); i++) {
                JSONObject h = hits.getJSONObject(i);
                String city = h.getString("name").replace(';', ' '), area = h.optString("admin1"), land = h.optString("country");
                String more = area.isEmpty() || area.equals(city) ? land : land.isEmpty() ? area : area + ", " + land;
                out.add(new String[]{more.isEmpty() ? city : city + ", " + more, String.format(Locale.ROOT, "%.2f;%.2f;%s",
                        h.getDouble("latitude"), h.getDouble("longitude"), city)});
            }
            return out;
        } catch (IOException | JSONException | RuntimeException offline) {
            return null;
        }
    }

    private static String get(String address) throws IOException {
        HttpURLConnection net = (HttpURLConnection) new URL(address).openConnection();
        net.setConnectTimeout(8000);
        net.setReadTimeout(8000);
        net.setRequestProperty("User-Agent", "GlassDock");   // instead of one naming the TV
        try (InputStream in = net.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[4096];
            for (int n; (n = in.read(part)) > 0; ) {
                out.write(part, 0, n);
                if (out.size() > 200_000) throw new IOException("too long");
            }
            return out.toString("UTF-8");
        } finally {
            net.disconnect();
        }
    }

    static String degrees(double celsius, boolean fahrenheit) {
        return Math.round(fahrenheit ? celsius * 1.8 + 32 : celsius) + "\u00b0";
    }

    /** 0 clear, 1 some clouds, 2 clouds, 3 fog, 4 rain, 5 snow, 6 thunder. */
    static int kind(int code) {
        return code <= 1 ? 0 : code == 2 ? 1 : code == 3 ? 2 : code <= 48 ? 3 : code <= 67 || code >= 80 && code <= 82 ? 4
                : code <= 86 ? 5 : 6;
    }

    /** The weather codes of the World Meteorological Organization in words. */
    static String name(int code) {
        return code == 0 ? "Clear" : code == 1 ? "Mostly clear" : code == 2 ? "Partly cloudy" : code == 3 ? "Cloudy"
                : code <= 48 ? "Fog" : code <= 57 ? "Drizzle" : code <= 67 ? "Rain" : code <= 77 ? "Snow"
                : code <= 82 ? "Showers" : code <= 86 ? "Snow" : "Thunderstorm";
    }

    /** Top and bottom colour of the sky behind the widget. */
    static int[] sky(int kind, boolean day) {
        if (!day) return kind <= 1 ? new int[]{0xFF0B1330, 0xFF2B3A6B} : new int[]{0xFF141A26, 0xFF39445A};
        return kind <= 1 ? new int[]{0xFF2F7FD6, 0xFF7CC0F5} : new int[]{0xFF5B728C, 0xFF9DB2C6};
    }

    private static void cloud(Canvas c, Paint p, float x, float y, float k, int colour) {
        p.setColor(colour);
        c.drawCircle(x - 20 * k, y + 4 * k, 15 * k, p);
        c.drawCircle(x, y - 7 * k, 21 * k, p);
        c.drawCircle(x + 21 * k, y + 3 * k, 16 * k, p);
        c.drawRoundRect(x - 35 * k, y + 1 * k, x + 37 * k, y + 19 * k, 9 * k, 9 * k, p);
    }

    /** The sign of the weather around x, y, about {@code size} wide. */
    static void sign(Canvas c, Paint p, int kind, boolean day, float x, float y, float size, int alpha) {
        float k = size / 100;
        int a = alpha << 24, white = a | 0xFFFFFF;
        p.setStyle(Paint.Style.FILL);
        if (kind <= 1) {
            float sx = kind == 0 ? x : x + 14 * k, sy = kind == 0 ? y : y - 14 * k, r = (kind == 0 ? 21 : 16) * k;
            if (day) {
                p.setColor(a | 0xFFD60A);
                c.drawCircle(sx, sy, r, p);
                p.setStrokeWidth(5 * k);
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 8; i++) {
                    float dx = (float) Math.cos(i * Math.PI / 4), dy = (float) Math.sin(i * Math.PI / 4);
                    c.drawLine(sx + dx * r * 1.45f, sy + dy * r * 1.45f, sx + dx * r * 1.85f, sy + dy * r * 1.85f, p);
                }
            } else {
                android.graphics.Path moon = new android.graphics.Path(), cut = new android.graphics.Path();
                moon.addCircle(sx, sy, r * 1.25f, android.graphics.Path.Direction.CW);
                cut.addCircle(sx + r * 0.65f, sy - r * 0.45f, r * 1.05f, android.graphics.Path.Direction.CW);
                moon.op(cut, android.graphics.Path.Op.DIFFERENCE);
                p.setColor(a | 0xF4EFD0);
                c.drawPath(moon, p);
            }
            if (kind == 1) cloud(c, p, x - 6 * k, y + 10 * k, k * 0.9f, white);
            return;
        }
        cloud(c, p, x, y - (kind == 2 ? 0 : 12 * k), k, white);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(5 * k);
        if (kind == 3) {
            p.setColor(a | 0xDDE4EA);
            c.drawLine(x - 32 * k, y + 20 * k, x + 32 * k, y + 20 * k, p);
            c.drawLine(x - 22 * k, y + 32 * k, x + 24 * k, y + 32 * k, p);
        } else if (kind == 4) {
            p.setColor(a | 0x64D2FF);
            for (int i = -1; i <= 1; i++) c.drawLine(x + (i * 20 + 3) * k, y + 18 * k, x + (i * 20 - 4) * k, y + 34 * k, p);
        } else if (kind == 5) {
            p.setColor(white);
            for (int i = -1; i <= 1; i++) c.drawCircle(x + i * 20 * k, y + (i == 0 ? 33 : 22) * k, 4.5f * k, p);
        } else if (kind == 6) {
            android.graphics.Path bolt = new android.graphics.Path();
            float[] at = {4, 8, -12, 28, -1, 28, -6, 44, 13, 22, 2, 22};
            for (int i = 0; i < at.length; i += 2) {
                if (i == 0) bolt.moveTo(x + at[0] * k, y + at[1] * k);
                else bolt.lineTo(x + at[i] * k, y + at[i + 1] * k);
            }
            bolt.close();
            p.setColor(a | 0xFFD60A);
            c.drawPath(bolt, p);
        }
    }
}
