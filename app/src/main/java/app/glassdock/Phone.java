package app.glassdock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A tiny web server for the phone, on the home network and only while its window is open. Every address begins with a
 * secret that changes each time and that only the QR code on the screen shows; without it the answer is always "not found".
 * It takes pictures, videos and text and gives out nothing but its own page.
 */
final class Phone {
    static final int UNKNOWN = 0, PICTURE = 1, VIDEO = 2;
    static final long MOST_PICTURE = 80_000_000, MOST_VIDEO = 4_000_000_000L;
    static final int MOST_TEXT = 4000;
    private static final int HEAD = 16_384, AT_ONCE = 6;

    interface Host {
        String page();

        /** Keeps a file; false when it is damaged or has no room. {@code first} are bytes already read of it. */
        boolean file(String name, int kind, boolean wallpaper, byte[] first, InputStream rest, long length) throws IOException;

        void text(String text);
    }

    private final Host host;
    private final ServerSocket door;
    private final Set<Socket> guests = ConcurrentHashMap.newKeySet();
    final String secret, address;
    private volatile boolean closed;

    Phone(InetAddress here, Host host) throws IOException {
        this.host = host;
        byte[] random = new byte[8];
        new SecureRandom().nextBytes(random);
        StringBuilder s = new StringBuilder();
        for (byte b : random) s.append(String.format(Locale.ROOT, "%02x", b & 255));
        secret = s.toString();
        door = new ServerSocket();
        door.bind(new InetSocketAddress(here, 0), 8);
        address = "http://" + here.getHostAddress() + ":" + door.getLocalPort() + "/" + secret + "/";
        Thread t = new Thread(this::listen, "phone");
        t.setDaemon(true);
        t.start();
    }

    /** Shuts the door; whatever is still on its way is dropped. */
    void close() {
        closed = true;
        quietly(door);
        for (Socket s : guests) quietly(s);
    }

    private static void quietly(java.io.Closeable c) {
        try {
            c.close();
        } catch (IOException already) {
            // Closed anyway.
        }
    }

    private void listen() {
        while (!closed) {
            Socket s;
            try {
                s = door.accept();
            } catch (IOException shut) {
                quietly(door);
                return;
            }
            if (guests.size() >= AT_ONCE) {
                quietly(s);
                continue;
            }
            guests.add(s);
            if (closed) quietly(s);
            Thread t = new Thread(() -> {
                try {
                    s.setSoTimeout(20_000);
                    answer(s.getInputStream(), s.getOutputStream());
                } catch (IOException | RuntimeException left) {
                    // The phone went away.
                } finally {
                    quietly(s);
                    guests.remove(s);
                }
            }, "phone-guest");
            t.setDaemon(true);
            t.start();
        }
    }

    private void answer(InputStream in, OutputStream out) throws IOException {
        String head = head(in);
        String[] lines = head.split("\r\n"), first = lines[0].split(" ");
        if (first.length != 3) {
            reply(out, "400 Bad Request", "", "text/plain");
            return;
        }
        String method = first[0], path = first[1];
        if (!path.startsWith("/" + secret + "/")) {
            reply(out, "404 Not Found", "", "text/plain");
            return;
        }
        String rest = path.substring(secret.length() + 2), what = rest.split("\\?", 2)[0];
        if (method.equals("GET") && what.isEmpty()) {
            reply(out, "200 OK", host.page(), "text/html; charset=utf-8");
            return;
        }
        long length = length(lines);
        if (!method.equals("POST") || length < 0) {
            reply(out, method.equals("POST") ? "411 Length Required" : "404 Not Found", "", "text/plain");
            return;
        }
        if (what.equals("text")) {
            byte[] all = length > MOST_TEXT * 4L ? null : exactly(in, (int) length);
            String text = all == null ? "" : new String(all, StandardCharsets.UTF_8).trim();
            if (text.isEmpty() || text.length() > MOST_TEXT) reply(out, "413 Too Long", "", "text/plain");
            else {
                host.text(text);
                reply(out, "200 OK", "ok", "text/plain");
            }
            return;
        }
        if (!what.equals("file") && !what.equals("wallpaper")) {
            reply(out, "404 Not Found", "", "text/plain");
            return;
        }
        byte[] start = exactly(in, (int) Math.min(32, length));
        int kind = kind(start);
        boolean wallpaper = what.equals("wallpaper");
        if (kind == UNKNOWN || wallpaper && kind != PICTURE) reply(out, "415 Unsupported", "", "text/plain");
        else if (length > (kind == PICTURE ? MOST_PICTURE : MOST_VIDEO)) reply(out, "413 Too Long", "", "text/plain");
        else {
            boolean kept = host.file(clean(query(rest).get("name")), kind, wallpaper, start, new Rest(in, length - start.length), length);
            reply(out, kept ? "200 OK" : "507 Not Kept", kept ? "ok" : "", "text/plain");
        }
    }

    /** The lines before the empty one. */
    static String head(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int end = 0;
        while (end < 4) {
            int b = in.read();
            if (b < 0 || out.size() >= HEAD) throw new IOException("no request");
            out.write(b);
            end = b == (end % 2 == 0 ? '\r' : '\n') ? end + 1 : b == '\r' ? 1 : 0;
        }
        return out.toString("ISO-8859-1");
    }

    private static long length(String[] lines) {
        for (String line : lines) {
            String s = line.toLowerCase(Locale.ROOT);
            if (s.startsWith("content-length:") && s.substring(15).trim().matches("[0-9]{1,12}")) return Long.parseLong(s.substring(15).trim());
        }
        return -1;
    }

    private static byte[] exactly(InputStream in, int n) throws IOException {
        byte[] out = new byte[n];
        for (int at = 0; at < n; ) {
            int got = in.read(out, at, n - at);
            if (got < 0) throw new IOException("cut off");
            at += got;
        }
        return out;
    }

    static Map<String, String> query(String path) {
        Map<String, String> out = new HashMap<>();
        int q = path.indexOf('?');
        if (q >= 0) for (String part : path.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) try {
                out.put(part.substring(0, eq), URLDecoder.decode(part.substring(eq + 1), "UTF-8"));
            } catch (IOException | IllegalArgumentException strange) {
                // Goes on without a name.
            }
        }
        return out;
    }

    /** A plain file name: no folders, no signs that mean something to a system, never hidden. */
    static String clean(String name) {
        String s = name == null ? "" : name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        s = s.replaceAll("[\\p{Cntrl}:*?\"<>|%]", "").trim().replaceFirst("^[.]+", "");
        int dot = s.lastIndexOf('.');
        if (dot > 0) s = s.substring(0, dot);   // the ending follows from what the file is
        if (s.length() > 60) s = s.substring(0, Character.isHighSurrogate(s.charAt(59)) ? 59 : 60);
        return s.trim();
    }

    /** What a file is, by how it begins and not by what it says it is. */
    static int kind(byte[] b) {
        return mime(b).startsWith("image/") ? PICTURE : mime(b).startsWith("video/") ? VIDEO : UNKNOWN;
    }

    static String mime(byte[] b) {
        String s = new String(b, 0, Math.min(16, b.length), StandardCharsets.ISO_8859_1);
        if (s.startsWith("\u00ff\u00d8\u00ff")) return "image/jpeg";
        if (s.startsWith("\u0089PNG\r\n")) return "image/png";
        if (s.startsWith("GIF8")) return "image/gif";
        if (s.length() >= 12 && s.startsWith("RIFF") && s.startsWith("WEBP", 8)) return "image/webp";
        if (s.length() >= 12 && s.startsWith("ftyp", 4)) {
            String brand = s.substring(8, 12);
            return brand.matches("hei[cxms]|hev[cxms]|mif1|msf1") ? "image/heic" : brand.equals("avif") ? "image/avif"
                    : brand.equals("qt  ") ? "video/quicktime" : "video/mp4";
        }
        return s.startsWith("\u001aE\u00df\u00a3") ? "video/x-matroska" : "";
    }

    static String ending(String mime) {
        return mime.equals("image/jpeg") ? ".jpg" : mime.equals("video/quicktime") ? ".mov" : mime.equals("video/x-matroska") ? ".mkv"
                : "." + mime.substring(mime.indexOf('/') + 1);
    }

    private static void reply(OutputStream out, String status, String body, String type) throws IOException {
        byte[] all = body.getBytes(StandardCharsets.UTF_8);
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + all.length + "\r\nConnection: close\r\n"
                + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n"
                + "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src data:\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        out.write(all);
        out.flush();
    }

    /** The rest of one file; an end that comes too early is an error, so that half a picture is never kept. */
    private static final class Rest extends InputStream {
        private final InputStream in;
        private long left;

        Rest(InputStream in, long left) {
            this.in = in;
            this.left = left;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) throw new IOException("cut off");
            left -= n;
            return n;
        }
    }
}
