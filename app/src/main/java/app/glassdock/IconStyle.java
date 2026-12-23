package app.glassdock;

/**
 * The four looks of app icons: as they are, dark, clear glass, or in the accent colour. TV apps bring one flat picture,
 * so the symbol is first told apart from its background: by its transparency, or else by its distance from the colour
 * along the edge.
 */
final class IconStyle {
    static final int DEFAULT = 0, DARK = 1, CLEAR = 2, TINTED = 3;
    static final String[] NAMES = {"Default", "Dark", "Clear", "Tinted"};
    /** Top and bottom colour of the plate behind the symbol. */
    static final int[][] PLATES = {null, {0xFF35353A, 0xFF161618}, {0x70808089, 0x66505058}, {0xFF2F2F34, 0xFF18181A}};

    private IconStyle() {
    }

    /** The symbol alone, in its new colours, from an icon of n x n pixels that stood on a plate of the given colour. */
    static int[] symbol(int[] px, int n, int plate, int style, int accent) {
        int e = n / 12, count = 0;
        boolean solid = true;
        float[] back = {0, 0, 0};
        float spread = 0;
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 48; i++) {
                int along = e + (n - 1 - 2 * e) * (i % 12) / 11, far = n - 1 - e;
                int p = i < 12 ? px[e * n + along] : i < 24 ? px[far * n + along]
                        : i < 36 ? px[along * n + e] : px[along * n + far];
                if (round == 0) {
                    solid &= p >>> 24 > 200;
                    for (int k = 0; k < 3; k++) back[k] += part(p, k) / 48;
                } else spread += distance(p, back) / 48;
            }
        }
        if (!solid) for (int k = 0; k < 3; k++) back[k] = part(plate, k);
        boolean busy = solid && spread > 0.12f;
        float under = light(back), colourful = Math.max(back[0], Math.max(back[1], back[2]))
                - Math.min(back[0], Math.min(back[1], back[2]));
        int[] out = new int[n * n];
        float[] c = new float[3];
        for (int i = 0; i < out.length; i++) {
            int p = px[i];
            for (int k = 0; k < 3; k++) c[k] = part(p, k);
            float light = light(c), there = (p >>> 24) / 255f;
            if (style == DARK && (busy || solid && under < 0.2f)) {   // a photo, or dark already
                float keep = busy ? 0.8f : 1;
                out[i] = colour(there, c[0] * keep, c[1] * keep, c[2] * keep);
                continue;
            }
            if (solid) {
                there = busy ? step(0.1f, 0.35f, Math.abs(light - under)) : step(0.05f, 0.28f, distance(p, back));
                if (there > 0) for (int k = 0; k < 3; k++) {   // take the background out of soft edges
                    c[k] = Math.max(0, Math.min(1, back[k] + (c[k] - back[k]) / there));
                }
                light = light(c);
            }
            boolean shadow = !solid && light < 0.1f && there < 0.4f;
            if (style != DARK) {
                float strong = Math.min(1, Math.abs(light - under) * 1.6f), a = shadow ? 0 : there * (0.6f + 0.4f * strong);
                float white = style == CLEAR ? 1 : 0.4f * strong;
                out[i] = colour(a, blend(part(accent, 0), white), blend(part(accent, 1), white), blend(part(accent, 2), white));
                continue;
            }
            float most = Math.max(c[0], Math.max(c[1], c[2])), vivid = most - Math.min(c[0], Math.min(c[1], c[2]));
            if (!shadow && colourful > 0.25f && vivid < 0.15f && light > 0.6f) {   // white on blue becomes blue on black
                float peak = Math.max(back[0], Math.max(back[1], back[2]));
                for (int k = 0; k < 3; k++) c[k] = blend(back[k] / peak, 0.22f) * light;
            } else if (!shadow && vivid < 0.2f && light < 0.45f) {                 // black on white becomes white on black
                for (int k = 0; k < 3; k++) c[k] = 1 - c[k];
            }
            out[i] = colour(there, c[0], c[1], c[2]);
        }
        return out;
    }

    private static float blend(float from, float white) {
        return from + (1 - from) * white;
    }

    private static float part(int colour, int k) {
        return (colour >> 16 - 8 * k & 255) / 255f;
    }

    private static float light(float[] c) {
        return 0.3f * c[0] + 0.59f * c[1] + 0.11f * c[2];
    }

    private static float distance(int colour, float[] to) {
        float most = 0;
        for (int k = 0; k < 3; k++) most = Math.max(most, Math.abs(part(colour, k) - to[k]));
        return most;
    }

    private static float step(float from, float to, float x) {
        float t = Math.max(0, Math.min(1, (x - from) / (to - from)));
        return t * t * (3 - 2 * t);
    }

    private static int colour(float a, float r, float g, float b) {
        return Math.round(a * 255) << 24 | Math.round(r * 255) << 16 | Math.round(g * 255) << 8 | Math.round(b * 255);
    }
}
