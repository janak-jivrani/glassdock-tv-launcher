package app.glassdock;

import java.nio.charset.StandardCharsets;

/** Makes the QR code for an address of up to 106 letters. Nothing is asked of the internet for it. */
final class Qr {
    private static final int[] DATA = {19, 34, 55, 80, 108}, CHECK = {7, 10, 15, 20, 26};   // versions 1 to 5, level L

    private Qr() {
    }

    /** The dark squares, row by row, without the white rim; null when the text is too long. */
    static boolean[][] of(String text) {
        byte[] in = text.getBytes(StandardCharsets.UTF_8);
        int v = 0;
        while (v < DATA.length && in.length + 2 > DATA[v]) v++;
        if (v == DATA.length) return null;
        int[] code = codewords(in, DATA[v], CHECK[v]);
        int n = 21 + 4 * v;
        boolean[][] best = null;
        int least = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = draw(code, n, mask);
            int bad = penalty(m);
            if (bad < least) {
                least = bad;
                best = m;
            }
        }
        return best;
    }

    private static int[] codewords(byte[] in, int data, int check) {
        int[] out = new int[data + check];
        // Four bits "bytes follow", eight bits of length, the bytes, four bits of end: everything is shifted by half a byte.
        int[] half = new int[2 * data];
        int at = 0;
        half[at++] = 4;
        half[at++] = in.length >> 4;
        half[at++] = in.length & 15;
        for (byte b : in) {
            half[at++] = (b & 255) >> 4;
            half[at++] = b & 15;
        }
        if (at < half.length) half[at++] = 0;
        int used = (at + 1) / 2;
        for (int i = 0; i < data; i++) out[i] = i < used ? half[2 * i] << 4 | half[2 * i + 1] : (i - used) % 2 == 0 ? 0xEC : 0x11;
        // Reed-Solomon over GF(256): the rest of a division by the generator polynomial.
        int[] gen = new int[check];
        gen[check - 1] = 1;
        int root = 1;
        for (int i = 0; i < check; i++) {
            for (int j = 0; j < check; j++) {
                gen[j] = times(gen[j], root);
                if (j + 1 < check) gen[j] ^= gen[j + 1];
            }
            root = times(root, 2);
        }
        int[] rest = new int[check];
        for (int i = 0; i < data; i++) {
            int f = out[i] ^ rest[0];
            System.arraycopy(rest, 1, rest, 0, check - 1);
            rest[check - 1] = 0;
            for (int j = 0; j < check; j++) rest[j] ^= times(gen[j], f);
        }
        System.arraycopy(rest, 0, out, data, check);
        return out;
    }

    static int times(int a, int b) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = z << 1 ^ (z >>> 7) * 0x11D;
            z ^= (b >>> i & 1) * a;
        }
        return z;
    }

    private static boolean[][] draw(int[] code, int n, int mask) {
        boolean[][] m = new boolean[n][n], fixed = new boolean[n][n];
        int[][] corners = {{3, 3}, {3, n - 4}, {n - 4, 3}};
        for (int i = 0; i < n; i++) {
            m[6][i] = m[i][6] = i % 2 == 0;
            fixed[6][i] = fixed[i][6] = true;
        }
        for (int[] at : corners) for (int y = -4; y <= 4; y++) for (int x = -4; x <= 4; x++) {
            int r = at[0] + y, c = at[1] + x, d = Math.max(Math.abs(x), Math.abs(y));
            if (r < 0 || c < 0 || r >= n || c >= n) continue;
            m[r][c] = d != 2 && d != 4;
            fixed[r][c] = true;
        }
        if (n > 21) for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
            m[n - 7 + y][n - 7 + x] = Math.max(Math.abs(x), Math.abs(y)) != 1;
            fixed[n - 7 + y][n - 7 + x] = true;
        }
        int rest = 1 << 3 | mask, bits;
        for (int i = 0; i < 10; i++) rest = rest << 1 ^ (rest >>> 9) * 0x537;
        bits = ((1 << 3 | mask) << 10 | rest) ^ 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean on = (bits >>> i & 1) == 1;
            int[] a = i < 6 ? new int[]{i, 8} : i < 8 ? new int[]{i + 1, 8} : i == 8 ? new int[]{8, 7} : new int[]{8, 14 - i};
            int[] b = i < 8 ? new int[]{8, n - 1 - i} : new int[]{n - 15 + i, 8};
            m[a[0]][a[1]] = m[b[0]][b[1]] = on;
            fixed[a[0]][a[1]] = fixed[b[0]][b[1]] = true;
        }
        m[n - 8][8] = fixed[n - 8][8] = true;
        int at = 0;
        for (int right = n - 1; right > 0; right -= 2) {
            if (right == 6) right = 5;
            for (int i = 0; i < n; i++) for (int j = 0; j < 2; j++) {
                int c = right - j, r = (right + 1 & 2) == 0 ? n - 1 - i : i;
                if (fixed[r][c]) continue;
                boolean on = at < code.length * 8 && (code[at >> 3] >>> 7 - (at & 7) & 1) == 1;
                at++;
                m[r][c] = on ^ masked(mask, r, c);
            }
        }
        return m;
    }

    private static boolean masked(int mask, int r, int c) {
        switch (mask) {
            case 0: return (r + c) % 2 == 0;
            case 1: return r % 2 == 0;
            case 2: return c % 3 == 0;
            case 3: return (r + c) % 3 == 0;
            case 4: return (r / 2 + c / 3) % 2 == 0;
            case 5: return r * c % 2 + r * c % 3 == 0;
            case 6: return (r * c % 2 + r * c % 3) % 2 == 0;
            default: return ((r + c) % 2 + r * c % 3) % 2 == 0;
        }
    }

    /** Long runs, blocks and an uneven share of dark squares make a code harder to read. */
    private static int penalty(boolean[][] m) {
        int n = m.length, bad = 0, dark = 0;
        for (int turn = 0; turn < 2; turn++) for (int i = 0; i < n; i++) {
            int run = 1;
            for (int j = 1; j <= n; j++) {
                if (j < n && (turn == 0 ? m[i][j] == m[i][j - 1] : m[j][i] == m[j - 1][i])) run++;
                else {
                    if (run >= 5) bad += run - 2;
                    run = 1;
                }
            }
        }
        for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) {
            if (m[i][j]) dark++;
            if (i > 0 && j > 0 && m[i][j] == m[i - 1][j] && m[i][j] == m[i][j - 1] && m[i][j] == m[i - 1][j - 1]) bad += 3;
        }
        return bad + Math.abs(dark * 20 - n * n * 10) / (n * n) * 10;
    }
}
