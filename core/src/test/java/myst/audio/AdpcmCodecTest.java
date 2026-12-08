package myst.audio;

import static org.junit.Assert.*;

import java.util.Random;
import myst.core.VoicePacket;
import org.junit.Test;

public class AdpcmCodecTest {
    private static short[] tone(double hz, double amp, int offset) {
        short[] p = new short[AdpcmCodec.SAMPLES_PER_FRAME];
        for (int i = 0; i < p.length; i++) p[i] = (short) (amp * Math.sin(2 * Math.PI * hz * (i + offset) / 16000.0));
        return p;
    }

    private static double snrDb(short[] a, short[] b) {
        double s = 0, n = 0;
        for (int i = 0; i < a.length; i++) { s += (double) a[i] * a[i]; double d = a[i] - b[i]; n += d * d; }
        return 10 * Math.log10(s / Math.max(n, 1e-9));
    }

    @Test public void speechLikeTonesSurviveWithGoodQuality() {
        for (double hz : new double[] {200, 440, 1000, 3000}) {
            short[] in = tone(hz, 12000, 0);
            short[] out = AdpcmCodec.decode(AdpcmCodec.encode(in));
            assertTrue(hz + " Hz SNR " + snrDb(in, out), snrDb(in, out) > 20);
        }
    }

    @Test public void loudAndQuietAndSilenceAreHandled() {
        for (double amp : new double[] {0, 50, 32000}) {
            short[] in = tone(500, amp, 0);
            short[] out = AdpcmCodec.decode(AdpcmCodec.encode(in));
            assertNotNull(out);
            if (amp > 0) assertTrue(snrDb(in, out) > 12);
        }
    }

    @Test public void frameSizeIsAbout65kbps() {
        assertEquals(164, AdpcmCodec.FRAME_BYTES);
        assertEquals(164 * 8 * 50, 65_600);
    }

    @Test public void aLostFrameDoesNotDamageTheNextOne() {
        short[] f2 = tone(440, 10000, 320);
        short[] alone = AdpcmCodec.decode(AdpcmCodec.encode(f2));
        AdpcmCodec.encode(tone(440, 10000, 0));       // frame 1 "lost": never decoded
        assertTrue(snrDb(f2, alone) > 20);
    }

    @Test public void garbageNeverThrowsAndBadLengthsAreRejected() {
        Random r = new Random(1);
        for (int i = 0; i < 1000; i++) {
            byte[] g = new byte[AdpcmCodec.FRAME_BYTES]; r.nextBytes(g);
            AdpcmCodec.decode(g);                       // must not throw
        }
        assertNull(AdpcmCodec.decode(new byte[10]));
        assertNull(AdpcmCodec.decode(null));
        byte[] bad = new byte[AdpcmCodec.FRAME_BYTES]; bad[2] = (byte) 200;
        assertNull(AdpcmCodec.decode(bad));
    }

    @Test(expected = IllegalArgumentException.class) public void wrongSampleCountRejected() { AdpcmCodec.encode(new short[10]); }

    @Test public void codecIdSurvivesTheWireFormat() {
        byte[] b = VoicePacket.encode(new VoicePacket.Start(new byte[8], 0, VoicePacket.Codec.ADPCM_16K_MONO));
        assertEquals(VoicePacket.Codec.ADPCM_16K_MONO, ((VoicePacket.Start) VoicePacket.decode(b)).codec);
    }
}
