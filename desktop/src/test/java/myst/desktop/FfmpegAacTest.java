package myst.desktop;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.util.List;
import org.junit.Test;

/** Needs ffmpeg on the machine; skipped (not failed) without it. */
public class FfmpegAacTest {
    private static byte[] tone(double hz, int ms) {
        int n = 16 * ms; byte[] b = new byte[n * 2];
        for (int i = 0; i < n; i++) { short s = (short) (9000 * Math.sin(2 * Math.PI * hz * i / 16000.0)); b[2 * i] = (byte) s; b[2 * i + 1] = (byte) (s >> 8); }
        return b;
    }

    private static double rms(byte[] pcm, int from, int to) {
        double s = 0; int n = 0;
        for (int i = from; i + 1 < to && i + 1 < pcm.length; i += 2) { short v = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8)); s += (double) v * v; n++; }
        return Math.sqrt(s / Math.max(n, 1));
    }

    /** Frequency by counting zero crossings in the middle of the signal. */
    private static double freq(byte[] pcm) {
        int from = pcm.length / 4 & ~1, to = pcm.length * 3 / 4 & ~1, cross = 0; short prev = 0;
        for (int i = from; i + 1 < to; i += 2) { short v = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8)); if (i > from && ((prev < 0) != (v < 0))) cross++; prev = v; }
        return cross / 2.0 / ((to - from) / 2.0 / 16000.0);
    }

    @Test public void framesAreRawAacLcAndSurviveARoundTrip() throws Exception {
        assumeTrue(FfmpegAac.available());
        byte[] pcm = tone(600, 1500);
        List<byte[]> frames = FfmpegAac.encodeAll(pcm);
        assertTrue("got " + frames.size() + " frames", frames.size() >= 20);              // 1.5 s / 64 ms ≈ 23
        for (byte[] f : frames) {
            assertTrue("size " + f.length, f.length > 10 && f.length < 400);
            assertFalse("ADTS header must be stripped", (f[0] & 0xFF) == 0xFF && (f[1] & 0xF0) == 0xF0);
        }
        byte[] back = FfmpegAac.decodeAll(frames);
        assertTrue("decoded " + back.length + " bytes", back.length > 16000);
        assertEquals("pitch preserved", 600, freq(back), 40);
        assertTrue("level preserved", rms(back, back.length / 4, back.length * 3 / 4) > 4000);
    }

    @Test public void adtsHeaderMatchesAndroidDecoderConfig() {
        byte[] h = FfmpegAac.adts(new byte[100]);
        assertEquals(107, ((h[3] & 3) << 11) | ((h[4] & 0xFF) << 3) | ((h[5] & 0xE0) >> 5));
        // AudioSpecificConfig = object type (profile+1)=2 LC, freq index 8, channels 1  ->  0x14 0x08
        int profile = ((h[2] >> 6) & 3) + 1, freqIdx = (h[2] >> 2) & 0xF, ch = ((h[2] & 1) << 2) | ((h[3] >> 6) & 3);
        int asc = (profile << 11) | (freqIdx << 7) | (ch << 3);
        assertEquals(0x1408, asc);
    }

    @Test public void decoderSurvivesGarbageWithoutHanging() throws Exception {
        assumeTrue(FfmpegAac.available());
        byte[] junk = new byte[200]; new java.util.Random(1).nextBytes(junk);
        FfmpegAac.decodeAll(java.util.Arrays.asList(junk, junk));      // must return, not throw
    }
}
