package app.glassdock;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Translations. The English text is the key, and texts are translated where they are drawn. A number in a text counts
 * as {@code #}, so one entry "On screen: # of #" serves them all. Entries are in res/values-xx/phrases.xml.
 */
final class Text {
    static final String[] TAGS = {"", "en-IN", "hi-IN", "gu-IN"};
    static final String[] NAMES = {"Same as the TV", "English", "\u0939\u093f\u0928\u094d\u0926\u0940",
            "\u0a97\u0ac1\u0a9c\u0ab0\u0abe\u0aa4\u0ac0"};
    static volatile Map<String, String> phrases = Collections.emptyMap();

    private Text() {
    }

    static void load(Context c) {
        String tag = c.getSharedPreferences("dock_home", Context.MODE_PRIVATE).getString("language", "");
        Locale locale = tag.isEmpty() ? Resources.getSystem().getConfiguration().getLocales().get(0)
                : Locale.forLanguageTag(tag);
        Locale.setDefault(locale);   // dates follow the language too
        Configuration conf = new Configuration(c.getResources().getConfiguration());
        conf.setLocale(locale);
        Map<String, String> map = new HashMap<>();
        for (String line : c.createConfigurationContext(conf).getResources().getStringArray(R.array.phrases)) {
            int cut = line.indexOf('|');
            if (cut > 0) map.put(line.substring(0, cut), line.substring(cut + 1));
        }
        phrases = map;
    }

    static String t(String s) {
        Map<String, String> map = phrases;
        if (map.isEmpty() || s == null || s.isEmpty()) return s;
        String hit = map.get(s);
        if (hit != null) return hit;
        StringBuilder key = new StringBuilder();
        List<String> numbers = new java.util.ArrayList<>();
        for (int i = 0; i < s.length(); ) {
            int from = i;
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i > from) {
                numbers.add(s.substring(from, i));
                key.append('#');
            } else key.append(s.charAt(i++));
        }
        if (numbers.isEmpty() || (hit = map.get(key.toString())) == null) return s;
        StringBuilder out = new StringBuilder();
        int next = 0;
        for (int i = 0; i < hit.length(); i++) {
            if (hit.charAt(i) == '#' && next < numbers.size()) out.append(numbers.get(next++));
            else out.append(hit.charAt(i));
        }
        return out.toString();
    }

    /** Translates a pattern and puts a name into its {@code %s}. */
    static String f(String pattern, String name) {
        return t(pattern).replace("%s", name);
    }
}
