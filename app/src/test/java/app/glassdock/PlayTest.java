package app.glassdock;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The Play version must stay free of what Google Play may reject, also after changes are taken over from the full version. */
public class PlayTest {
    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), "UTF-8");
    }

    @Test public void nothingAsksForAccessibilityOrSecureSettings() throws IOException {
        List<Path> files;
        try (Stream<Path> all = Files.walk(Paths.get("src/main"))) {
            files = all.filter(p -> p.toString().matches(".*\\.(java|xml|html)")).collect(Collectors.toList());
        }
        assertTrue(files.size() > 40);
        for (Path file : files) {
            String s = read(file);
            for (String bad : new String[]{"AccessibilityService", "accessibilityservice", "WRITE_SECURE_SETTINGS", "Secure.put",
                    "Global.put", "ACCESSIBILITY_OVERLAY", "SYSTEM_ALERT_WINDOW", "QUERY_ALL_PACKAGES", "HomeService", "READ_MEDIA_"}) {
                assertFalse(file + ": " + bad, s.contains(bad));
            }
        }
    }

    @Test public void theStoreRulesForTvAreMet() throws IOException {
        String manifest = read(Paths.get("src/main/AndroidManifest.xml")), build = read(Paths.get("build.gradle"));
        assertTrue(manifest.contains("software.leanback\" android:required=\"true\""));
        assertTrue(manifest.contains("READ_EXTERNAL_STORAGE\" android:maxSdkVersion=\"32\""));
        assertTrue(manifest.contains("enableOnBackInvokedCallback=\"false\""));   // else Back is dead on Android 16
        assertTrue(build.contains("targetSdk 36"));
        assertFalse(Media.onlyOwn(32));
        assertTrue(Media.onlyOwn(33));
    }

    @Test public void thePrivacyPolicyCanBeOpened() throws IOException {
        assertTrue(Files.exists(Paths.get("../PRIVACY.md")));
        assertTrue(Policy.ADDRESS.endsWith("/PRIVACY.md"));
        assertNotNull(Qr.of(Policy.ADDRESS));
        for (String language : new String[]{"hi", "gu"}) {
            String phrases = read(Paths.get("src/main/res/values-" + language + "/phrases.xml")).replace("\\'", "'");
            for (String s : Policy.SHORT) assertTrue(s, phrases.contains(">" + s + "|"));
            assertTrue(phrases.contains(">Privacy policy|"));
        }
    }

    @Test public void noTextNamesAMissingFeature() throws IOException {
        for (String file : new String[]{"src/main/java/app/glassdock/DockActivity.java", "src/main/java/app/glassdock/ControlCenter.java",
                "src/main/res/values-hi/phrases.xml", "src/main/res/values-gu/phrases.xml"}) {
            String s = read(Paths.get(file));
            for (String gone : new String[]{"Night Shift", "Sleep timer", "Kids mode", "Screen Time", "helper", "install script"}) {
                assertFalse(file + ": " + gone, s.contains(gone));
            }
        }
    }

    @Test public void aBackupOfTheFullVersionCanBeRead() {
        Map<String, Object> back = Backup.read(Backup.HEAD + "\naccent=3\nshift_daily=1\nscreen_time=1\nkey_home2=Search\nkey_red=Finder\n"
                + "controls=Night Shift,Sound,Sleep timer,Focus\nshortcuts=1:41:focus1+shift1+sleep=30+off+dark\n");
        assertEquals(4, back.size());
        assertEquals(java.util.Arrays.asList("Sound", "Focus"), Controls.parse((String) back.get("controls")));
        assertEquals(java.util.Arrays.asList("focus1", "dark"), Shortcut.parse((String) back.get("shortcuts")).get(0).steps);
    }
}
