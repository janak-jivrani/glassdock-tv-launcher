package app.glassdock;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The server for the phone, asked over a real connection, and the QR code that leads to it. */
public class PhoneTest {
    private static final byte[] JPEG = new byte[5000];
    private final List<String> log = java.util.Collections.synchronizedList(new ArrayList<>());
    private Phone phone;

    static {
        JPEG[0] = (byte) 0xFF;
        JPEG[1] = (byte) 0xD8;
        JPEG[2] = (byte) 0xFF;
    }

    @Before public void open() throws IOException {
        phone = new Phone(InetAddress.getByName("127.0.0.1"), new Phone.Host() {
            @Override public String page() {
                return "<p>hello</p>";
            }

            @Override public boolean file(String name, int kind, boolean wallpaper, byte[] first, InputStream rest, long length) throws IOException {
                long n = first.length;
                byte[] part = new byte[999];
                for (int got; (got = rest.read(part)) > 0; ) n += got;
                log.add(name + " " + kind + " " + wallpaper + " " + n + " " + length);
                return !name.equals("full");
            }

            @Override public void text(String text) {
                log.add("text " + text);
            }
        });
    }

    @After public void close() {
        phone.close();
    }

    private String ask(String head, byte[] body) throws IOException {
        try (Socket s = new Socket("127.0.0.1", URI.create(phone.address).getPort())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(head.getBytes(StandardCharsets.UTF_8));
            s.getOutputStream().write(body);
            s.shutdownOutput();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[1000];
            try {
                for (int n; (n = s.getInputStream().read(part)) > 0; ) out.write(part, 0, n);
            } catch (IOException reset) {
                // Closed while we were still sending: the answer, if any, is already here.
            }
            return out.toString("UTF-8");
        }
    }

    private String post(String path, byte[] body) throws IOException {
        return ask("POST " + path + " HTTP/1.1\r\nHost: tv\r\nContent-Length: " + body.length + "\r\n\r\n", body);
    }

    @Test public void onlyTheSecretOpensTheDoor() throws IOException {
        assertTrue(phone.secret.matches("[0-9a-f]{16}"));
        assertTrue(ask("GET /" + phone.secret + "/ HTTP/1.1\r\n\r\n", new byte[0]).contains("<p>hello</p>"));
        for (String path : new String[]{"/", "/x/", "/" + phone.secret.substring(1) + "/", "/" + phone.secret, "/../" + phone.secret + "/", "/favicon.ico"}) {
            String answer = ask("GET " + path + " HTTP/1.1\r\n\r\n", new byte[0]);
            assertTrue(path, answer.startsWith("HTTP/1.1 404") && !answer.contains("hello"));
        }
        assertTrue(post("/0000000000000000/text", "hi".getBytes()).startsWith("HTTP/1.1 404"));
        assertTrue(log.isEmpty());
        phone.close();
        try {
            assertFalse(ask("GET /" + phone.secret + "/ HTTP/1.1\r\n\r\n", new byte[0]).contains("hello"));
        } catch (IOException shut) {
            // As it should be.
        }
    }

    @Test public void filesAndTextArriveWhole() throws IOException {
        String at = "/" + phone.secret + "/";
        assertTrue(post(at + "file?name=" + java.net.URLEncoder.encode("../../a/\u0a98\u0ab0 1.JPG", "UTF-8"), JPEG).startsWith("HTTP/1.1 200"));
        assertTrue(post(at + "wallpaper?name=x.jpg", JPEG).startsWith("HTTP/1.1 200"));
        assertTrue(post(at + "file?name=full.jpg", JPEG).startsWith("HTTP/1.1 507"));
        assertTrue(post(at + "text", " \u0928\u092e\u0938\u094d\u0924\u0947 TV ".getBytes(StandardCharsets.UTF_8)).startsWith("HTTP/1.1 200"));
        assertEquals(Arrays.asList("\u0a98\u0ab0 1 1 false 5000 5000", "x 1 true 5000 5000", "full 1 false 5000 5000", "text \u0928\u092e\u0938\u094d\u0924\u0947 TV"), log);
    }

    @Test public void junkIsRefused() throws IOException {
        String at = "/" + phone.secret + "/";
        assertTrue(post(at + "file?name=a.jpg", "#!/bin/sh".getBytes()).startsWith("HTTP/1.1 415"));
        assertTrue(post(at + "file?name=a.apk", "PK\u0003\u0004 and so on".getBytes()).startsWith("HTTP/1.1 415"));
        assertTrue(post(at + "file", new byte[0]).startsWith("HTTP/1.1 415"));
        assertTrue(post(at + "text", new byte[0]).startsWith("HTTP/1.1 413"));
        assertTrue(ask("POST " + at + "text HTTP/1.1\r\nContent-Length: 999999999\r\n\r\n", new byte[0]).startsWith("HTTP/1.1 413"));
        assertTrue(ask("POST " + at + "file HTTP/1.1\r\n\r\n", new byte[0]).startsWith("HTTP/1.1 411"));
        assertTrue(ask("POST " + at + "file HTTP/1.1\r\nContent-Length: 90000000\r\n\r\n", JPEG).startsWith("HTTP/1.1 413"));
        // Cut off in the middle: nothing is said to have been kept.
        assertFalse(ask("POST " + at + "file?name=cut.jpg HTTP/1.1\r\nContent-Length: 6000\r\n\r\n", JPEG).contains("200 OK"));
        byte[] endless = new byte[60_000];
        Arrays.fill(endless, (byte) 'a');
        assertEquals("", ask("GET /", endless));
        assertTrue(log.isEmpty());
        assertTrue("still there", ask("GET " + at + " HTTP/1.1\r\n\r\n", new byte[0]).contains("hello"));
    }

    @Test public void namesAreHarmless() {
        assertEquals("passwd", Phone.clean("../../etc/passwd"));
        assertEquals("a", Phone.clean("C:\\x\\a.png"));
        assertEquals("hidden", Phone.clean("...hidden.jpg"));
        assertEquals("", Phone.clean(null));
        assertEquals("", Phone.clean("\u0000\n%"));
        assertEquals(60, Phone.clean(String.join("", java.util.Collections.nCopies(99, "n"))).length());
        assertEquals("image/heic", Phone.mime("\0\0\0\u0018ftypheic\0\0\0\0".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals("video/quicktime", Phone.mime("\0\0\0\u0014ftypqt  \0\0\0\0".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals(Phone.VIDEO, Phone.kind("\0\0\0\u0018ftypmp42\0\0\0\0".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test public void thePageIsTranslatedAndAsksNobodyElse() throws IOException {
        String page = new String(Files.readAllBytes(Paths.get("src/main/res/raw/phone.html")), "UTF-8");
        String hindi = new String(Files.readAllBytes(Paths.get("src/main/res/values-hi/phrases.xml")), "UTF-8");
        Matcher m = Pattern.compile("\\{\\{(.+?)\\}\\}").matcher(page);
        int n = 0;
        while (m.find()) {
            n++;
            assertTrue(m.group(1), hindi.contains(">" + m.group(1) + "|"));
        }
        assertTrue(n > 8);
        assertFalse(page.contains("http://") || page.contains("https://") || page.contains("src="));
    }

    /** Reads a code back: undoes the mask, walks the same way through the squares and checks the bytes. */
    @Test public void theCodeSaysWhatItShould() {
        for (String text : new String[]{"a", "http://192.168.1.53:42645/0123456789abcdef/", "http://192.168.100.200:65535/0123456789abcdef/"
                + "0123456789012345678901234567890123456789"}) {
            boolean[][] m = Qr.of(text);
            int n = m.length, mask;
            int bits = 0;
            for (int i = 0; i < 15; i++) {
                boolean on = i < 6 ? m[i][8] : i < 8 ? m[i + 1][8] : i == 8 ? m[8][7] : m[8][14 - i];
                boolean twin = i < 8 ? m[8][n - 1 - i] : m[n - 15 + i][8];
                assertEquals(on, twin);
                if (on) bits |= 1 << i;
            }
            bits ^= 0x5412;
            assertEquals("level L", 1, bits >> 13);
            mask = bits >> 10 & 7;
            StringBuilder all = new StringBuilder();
            for (int right = n - 1, up = 1; right > 0; right -= 2, up ^= 1) {
                if (right == 6) right = 5;
                for (int i = 0; i < n; i++) for (int j = 0; j < 2; j++) {
                    int r = up == 1 ? n - 1 - i : i, c = right - j;
                    boolean fixed = r == 6 || c == 6 || r < 9 && c < 9 || r < 9 && c >= n - 8 || r >= n - 8 && c < 9
                            || n > 21 && Math.abs(r - (n - 7)) < 3 && Math.abs(c - (n - 7)) < 3;
                    if (fixed) continue;
                    boolean flip = mask == 0 ? (r + c) % 2 == 0 : mask == 1 ? r % 2 == 0 : mask == 2 ? c % 3 == 0 : mask == 3 ? (r + c) % 3 == 0
                            : mask == 4 ? (r / 2 + c / 3) % 2 == 0 : mask == 5 ? r * c % 2 + r * c % 3 == 0
                            : mask == 6 ? (r * c % 2 + r * c % 3) % 2 == 0 : ((r + c) % 2 + r * c % 3) % 2 == 0;
                    all.append(m[r][c] ^ flip ? '1' : '0');
                }
            }
            assertEquals("0100", all.substring(0, 4));
            int length = Integer.parseInt(all.substring(4, 12), 2);
            byte[] out = new byte[length];
            for (int i = 0; i < length; i++) out[i] = (byte) Integer.parseInt(all.substring(12 + 8 * i, 20 + 8 * i), 2);
            assertEquals(text, new String(out, StandardCharsets.UTF_8));
        }
        assertNull(Qr.of(String.join("", java.util.Collections.nCopies(107, "x"))));
    }

    @Test public void theButtonsKeepWorking() throws IOException {
        for (String q : Quick.ALL) assertTrue(q, Glyphs.has(q));
        for (String key : new String[]{"key_red_hold", "key_back", "key_play", "key_home2", "photos_from"}) assertTrue(key, Backup.covers(key));
        assertFalse(Backup.covers("key_home2_hold"));
        assertEquals("key_blue", Logic.colour(186));
        assertNull(Logic.colour(4));
        String s = new String(Files.readAllBytes(Paths.get("src/main/java/app/glassdock/DockActivity.java")), "UTF-8");
        for (String list : new String[]{"KEY_NAMES = {", "DOES = {"}) {
            Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(s.substring(s.indexOf(list), s.indexOf("}", s.indexOf(list))));
            while (m.find()) assertTrue(m.group(1), Glyphs.has(m.group(1)));
        }
    }
}
