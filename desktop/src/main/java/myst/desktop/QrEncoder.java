package myst.desktop;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal QR Code encoder (byte mode, error correction level M, versions 1..14, automatic mask choice). Written for the invite
 * link so another phone can scan it from the screen; no network and no third-party code. Returns the module grid (true = dark).
 */
final class QrEncoder {
    private QrEncoder() {}

    static final int MAX_VERSION = 14;
    private static final int[] ECC_PER_BLOCK_M = {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24};
    private static final int[] BLOCKS_M = {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9};

    /** @throws IllegalArgumentException if the text does not fit version 14 at level M (about 331 bytes) */
    static boolean[][] encode(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int ver = 1;
        for (; ver <= MAX_VERSION; ver++) {
            int cap = dataCodewords(ver);
            int ccBits = ver <= 9 ? 8 : 16;
            if (4 + ccBits + data.length * 8 <= cap * 8) break;
        }
        if (ver > MAX_VERSION) throw new IllegalArgumentException("too long for a QR code");

        // bit stream: mode 0100, count, bytes, terminator, padding
        List<Boolean> bits = new ArrayList<>();
        put(bits, 0x4, 4); put(bits, data.length, ver <= 9 ? 8 : 16);
        for (byte b : data) put(bits, b & 0xFF, 8);
        int capBits = dataCodewords(ver) * 8;
        put(bits, 0, Math.min(4, capBits - bits.size()));
        while (bits.size() % 8 != 0) bits.add(false);
        for (int pad = 0xEC; bits.size() < capBits; pad ^= 0xEC ^ 0x11) put(bits, pad, 8);
        byte[] cw = new byte[capBits / 8];
        for (int i = 0; i < bits.size(); i++) if (bits.get(i)) cw[i >> 3] |= 0x80 >> (i & 7);

        byte[] all = addEccAndInterleave(cw, ver);

        int size = ver * 4 + 17;
        boolean[][] dark = new boolean[size][size], fn = new boolean[size][size];
        drawFunctionPatterns(dark, fn, ver);
        drawCodewords(dark, fn, all);
        int best = 0; long bestPenalty = Long.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            applyMask(dark, fn, m);
            drawFormat(dark, fn, m);
            long p = penalty(dark);
            if (p < bestPenalty) { bestPenalty = p; best = m; }
            applyMask(dark, fn, m);                       // undo (XOR)
        }
        applyMask(dark, fn, best);
        drawFormat(dark, fn, best);
        return dark;
    }

    // ---------- sizes ----------
    private static int rawModules(int ver) {
        int r = (16 * ver + 128) * ver + 64;
        if (ver >= 2) { int n = ver / 7 + 2; r -= (25 * n - 10) * n - 55; if (ver >= 7) r -= 36; }
        return r;
    }
    private static int dataCodewords(int ver) { return rawModules(ver) / 8 - ECC_PER_BLOCK_M[ver] * BLOCKS_M[ver]; }

    private static void put(List<Boolean> b, int v, int n) { for (int i = n - 1; i >= 0; i--) b.add(((v >>> i) & 1) != 0); }

    // ---------- Reed-Solomon ----------
    private static byte[] addEccAndInterleave(byte[] data, int ver) {
        int blocks = BLOCKS_M[ver], eccLen = ECC_PER_BLOCK_M[ver], raw = rawModules(ver) / 8;
        int shortBlocks = blocks - raw % blocks, shortLen = raw / blocks - eccLen;
        byte[] gen = divisor(eccLen);
        byte[][] ds = new byte[blocks][], es = new byte[blocks][];
        for (int i = 0, k = 0; i < blocks; i++) {
            int len = shortLen + (i < shortBlocks ? 0 : 1);
            ds[i] = java.util.Arrays.copyOfRange(data, k, k + len); k += len;
            es[i] = remainder(ds[i], gen);
        }
        byte[] out = new byte[raw];
        int o = 0;
        for (int i = 0; i <= shortLen; i++) for (int j = 0; j < blocks; j++) if (i < ds[j].length) out[o++] = ds[j][i];
        for (int i = 0; i < eccLen; i++) for (int j = 0; j < blocks; j++) out[o++] = es[j][i];
        return out;
    }

    private static byte[] divisor(int degree) {
        byte[] r = new byte[degree]; r[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) { r[j] = (byte) mul(r[j] & 0xFF, root); if (j + 1 < degree) r[j] ^= r[j + 1]; }
            root = mul(root, 2);
        }
        return r;
    }
    private static byte[] remainder(byte[] data, byte[] gen) {
        byte[] r = new byte[gen.length];
        for (byte b : data) {
            int f = (b ^ r[0]) & 0xFF;
            System.arraycopy(r, 1, r, 0, r.length - 1); r[r.length - 1] = 0;
            for (int i = 0; i < r.length; i++) r[i] ^= (byte) mul(gen[i] & 0xFF, f);
        }
        return r;
    }
    private static int mul(int x, int y) { int z = 0; for (int i = 7; i >= 0; i--) { z = (z << 1) ^ ((z >>> 7) * 0x11D); z ^= ((y >>> i) & 1) * x; } return z; }

    // ---------- drawing ----------
    private static void set(boolean[][] d, boolean[][] f, int x, int y, boolean v) { d[y][x] = v; f[y][x] = true; }

    private static void drawFunctionPatterns(boolean[][] d, boolean[][] f, int ver) {
        int size = d.length;
        for (int i = 0; i < size; i++) { set(d, f, 6, i, i % 2 == 0); set(d, f, i, 6, i % 2 == 0); }
        finder(d, f, 3, 3); finder(d, f, size - 4, 3); finder(d, f, 3, size - 4);
        int[] pos = alignPositions(ver);
        int n = pos.length;
        for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) {
            if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue;
            for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) set(d, f, pos[i] + dx, pos[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        }
        drawFormat(d, f, 0);                               // reserve (rewritten later)
        if (ver >= 7) {
            int rem = ver;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            long bits = ((long) ver << 12) | rem;
            for (int i = 0; i < 18; i++) {
                boolean b = ((bits >>> i) & 1) != 0; int a = size - 11 + i % 3, c = i / 3;
                set(d, f, a, c, b); set(d, f, c, a, b);
            }
        }
    }

    private static void finder(boolean[][] d, boolean[][] f, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) {
            int dist = Math.max(Math.abs(dx), Math.abs(dy)), x = cx + dx, y = cy + dy;
            if (x >= 0 && x < d.length && y >= 0 && y < d.length) set(d, f, x, y, dist != 2 && dist != 4);
        }
    }

    private static int[] alignPositions(int ver) {
        if (ver == 1) return new int[0];
        int n = ver / 7 + 2, size = ver * 4 + 17;
        int step = (ver * 8 + n * 2 + 1) / (n * 2 - 2) / 2 * 2;   // Nayuki: (ver*4 + n*2 + 1) / (n*2 - 2) * 2
        step = (ver * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
        int[] r = new int[n]; r[0] = 6;
        for (int i = n - 1, p = size - 7; i >= 1; i--, p -= step) r[i] = p;
        return r;
    }

    private static void drawFormat(boolean[][] d, boolean[][] f, int mask) {
        int size = d.length;
        int data = (0 << 3) | mask;                         // level M = 00
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(d, f, 8, i, bit(bits, i));
        set(d, f, 8, 7, bit(bits, 6)); set(d, f, 8, 8, bit(bits, 7)); set(d, f, 7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) set(d, f, 14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) set(d, f, size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) set(d, f, 8, size - 15 + i, bit(bits, i));
        set(d, f, 8, size - 8, true);
    }
    private static boolean bit(int v, int i) { return ((v >>> i) & 1) != 0; }

    private static void drawCodewords(boolean[][] d, boolean[][] f, byte[] data) {
        int size = d.length, i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) for (int j = 0; j < 2; j++) {
                int x = right - j; boolean up = ((right + 1) & 2) == 0; int y = up ? size - 1 - vert : vert;
                if (!f[y][x] && i < data.length * 8) { d[y][x] = bit(data[i >>> 3] & 0xFF, 7 - (i & 7)); i++; }
            }
        }
    }

    private static void applyMask(boolean[][] d, boolean[][] f, int m) {
        for (int y = 0; y < d.length; y++) for (int x = 0; x < d.length; x++) {
            boolean inv;
            switch (m) {
                case 0: inv = (x + y) % 2 == 0; break;
                case 1: inv = y % 2 == 0; break;
                case 2: inv = x % 3 == 0; break;
                case 3: inv = (x + y) % 3 == 0; break;
                case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
            }
            if (!f[y][x] && inv) d[y][x] = !d[y][x];
        }
    }

    private static long penalty(boolean[][] d) {
        int n = d.length; long p = 0;
        for (int pass = 0; pass < 2; pass++) {                       // rows then columns
            for (int a = 0; a < n; a++) {
                int run = 1; StringBuilder s = new StringBuilder();
                for (int b = 0; b < n; b++) {
                    boolean v = pass == 0 ? d[a][b] : d[b][a];
                    s.append(v ? '1' : '0');
                    if (b > 0) { boolean pv = pass == 0 ? d[a][b - 1] : d[b - 1][a]; if (v == pv) { run++; if (run == 5) p += 3; else if (run > 5) p++; } else run = 1; }
                }
                String t = s.toString();
                for (String pat : new String[] {"10111010000", "00001011101"}) for (int i = t.indexOf(pat); i >= 0; i = t.indexOf(pat, i + 1)) p += 40;
            }
        }
        for (int y = 0; y < n - 1; y++) for (int x = 0; x < n - 1; x++) if (d[y][x] == d[y][x + 1] && d[y][x] == d[y + 1][x] && d[y][x] == d[y + 1][x + 1]) p += 3;
        int dark = 0; for (boolean[] r : d) for (boolean v : r) if (v) dark++;
        int total = n * n, k = (int) ((Math.abs(dark * 20L - total * 10L) + total - 1) / total) - 1;
        return p + Math.max(k, 0) * 10L;
    }

    /** Black-on-white image with a 4-module quiet zone, for scanners. */
    static java.awt.image.BufferedImage toImage(boolean[][] m, int scale) {
        int quiet = 4, n = m.length, px = (n + 2 * quiet) * scale;
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(px, px, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < px; y++) for (int x = 0; x < px; x++) {
            int mx = x / scale - quiet, my = y / scale - quiet;
            boolean dk = mx >= 0 && my >= 0 && mx < n && my < n && m[my][mx];
            img.setRGB(x, y, dk ? 0x000000 : 0xFFFFFF);
        }
        return img;
    }
}
