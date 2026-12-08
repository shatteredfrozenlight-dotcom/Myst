package myst.desktop;

import static org.junit.Assert.*;

import java.io.File;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.Test;

/**
 * Writes QR images for a range of lengths so an independent decoder can read them (tools/ci/qr-check.py); the unit tests
 * here check structure. Decoding is verified with zxing-cpp during development: run tools/ci/qr-check.sh.
 */
public class QrEncoderTest {
    @Test public void sizeGrowsWithTheTextAndMatchesTheVersionFormula() {
        assertEquals(21, QrEncoder.encode("hi").length);                          // version 1
        int last = 0;
        for (int len : new int[] {10, 40, 80, 120, 200, 300}) {
            int n = QrEncoder.encode(rand(len, 1)).length;
            assertTrue(n >= last); assertEquals(0, (n - 17) % 4); last = n;
        }
    }

    @Test(expected = IllegalArgumentException.class) public void tooLongIsRejected() { QrEncoder.encode(rand(400, 2)); }

    @Test public void finderPatternsAreInThreeCorners() {
        boolean[][] m = QrEncoder.encode("myst://join/test");
        int n = m.length;
        int[][] corners = {{0, 0}, {n - 7, 0}, {0, n - 7}};
        for (int[] c : corners) {
            for (int i = 0; i < 7; i++) for (int j = 0; j < 7; j++) {
                boolean edge = i == 0 || j == 0 || i == 6 || j == 6, core = i >= 2 && i <= 4 && j >= 2 && j <= 4;
                assertEquals(edge || core, m[c[1] + j][c[0] + i]);
            }
        }
    }

    @Test public void writeSamplesForTheExternalDecoder() throws Exception {
        String dir = System.getProperty("qr.out");
        if (dir == null) return;
        new File(dir).mkdirs();
        String invite = "myst://join/" + rand(43, 5) + "?n=" + rand(14, 6) + "&o=" + rand(43, 7);
        for (int len : new int[] {1, 10, 17, 32, 53, 78, 106, 122, 152, 180, 220, 270, 331}) {
            ImageIO.write(QrEncoder.toImage(QrEncoder.encode(rand(len, len)), 6), "png", new File(dir, "len" + len + ".png"));
        }
        ImageIO.write(QrEncoder.toImage(QrEncoder.encode(invite), 6), "png", new File(dir, "invite.png"));
        java.nio.file.Files.write(new File(dir, "invite.txt").toPath(), invite.getBytes("UTF-8"));
        for (int len : new int[] {1, 10, 17, 32, 53, 78, 106, 122, 152, 180, 220, 270, 331}) java.nio.file.Files.write(new File(dir, "len" + len + ".txt").toPath(), rand(len, len).getBytes("UTF-8"));
    }

    static String rand(int n, long seed) {
        Random r = new Random(seed); String a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"; StringBuilder s = new StringBuilder();
        for (int i = 0; i < n; i++) s.append(a.charAt(r.nextInt(a.length())));
        return s.toString();
    }
}
