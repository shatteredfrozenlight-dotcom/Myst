package myst.desktop;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class FfmpegOpusTest {
    static byte[] sine(int ms) {
        int n = 16 * ms; byte[] b = new byte[n * 2];
        for (int i = 0; i < n; i++) { short v = (short) (12000 * Math.sin(2 * Math.PI * 440 * i / 16000.0)); b[2 * i] = (byte) v; b[2 * i + 1] = (byte) (v >> 8); }
        return b;
    }

    /** Real Opus packets from ffmpeg's libopus, taken out of the Ogg it writes. */
    static List<byte[]> realOpusPackets() throws Exception {
        Process p = new ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "s16le", "-ar", "16000", "-ac", "1", "-i", "pipe:0",
            "-c:a", "libopus", "-application", "voip", "-frame_duration", "20", "-b:a", "24k", "-f", "ogg", "pipe:1").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        Thread w = new Thread(() -> { try { p.getOutputStream().write(sine(1000)); p.getOutputStream().close(); } catch (Exception e) { } });
        w.start();
        byte[] ogg; try (InputStream in = p.getInputStream()) { ogg = in.readAllBytes(); }
        p.waitFor();
        return packetsOf(ogg);
    }

    static List<byte[]> packetsOf(byte[] ogg) {
        List<byte[]> out = new ArrayList<>(); ByteArrayOutputStream cur = new ByteArrayOutputStream(); int pos = 0, idx = 0;
        while (pos + 27 <= ogg.length && ogg[pos] == 'O') {
            int segs = ogg[pos + 26] & 0xFF, data = pos + 27 + segs;
            for (int i = 0; i < segs; i++) { int l = ogg[pos + 27 + i] & 0xFF; cur.write(ogg, data, l); data += l; if (l < 255) { if (idx++ >= 2) out.add(cur.toByteArray()); cur.reset(); } }
            pos = data;
        }
        return out;
    }

    static double rms(byte[] pcm) { double s = 0; int n = pcm.length / 2; for (int i = 0; i < n; i++) { short v = (short) ((pcm[2 * i] & 0xFF) | (pcm[2 * i + 1] << 8)); s += (double) v * v; } return n == 0 ? 0 : Math.sqrt(s / n); }

    @Test public void realOpusDecodesToAudibleSound() throws Exception {
        assumeTrue(FfmpegAac.available());
        List<byte[]> pk = realOpusPackets();
        assertTrue("ffmpeg produced packets", pk.size() > 20);
        for (byte[] p : pk) assertTrue("recognised as Opus", FfmpegOpus.looksLikeOpus(p));
        byte[] pcm = FfmpegOpus.decodeAll(pk);
        assertTrue("got " + pcm.length + " bytes", pcm.length > 16000);
        assertTrue("rms " + rms(pcm), rms(pcm) > 3000);
    }

    @Test public void aacFramesAreNeverMistakenForOpus() throws Exception {
        assumeTrue(FfmpegAac.available());
        for (byte[] f : FfmpegAac.encodeAll(sine(1000))) assertFalse(FfmpegOpus.looksLikeOpus(f));
    }

    @Test public void opusLabelledAsAacPlaysThroughAudioIo() throws Exception {
        assumeTrue(FfmpegAac.available());
        ByteArrayOutputStream heard = new ByteArrayOutputStream();
        AudioIo.Devices d = new AudioIo.Devices() {
            public AudioIo.PcmIn openMic() { throw new UnsupportedOperationException(); }
            public AudioIo.PcmOut openSpeaker() { return new AudioIo.PcmOut() { public void write(byte[] b, int n) { synchronized (heard) { heard.write(b, 0, n); } } public void close() { } }; }
        };
        AudioIo io = new AudioIo(true, d);
        io.play(myst.core.VoicePacket.Codec.AAC_LC_16K_MONO, realOpusPackets());
        for (int i = 0; i < 40 && heard.size() < 16000; i++) Thread.sleep(100);
        io.shutdown();
        synchronized (heard) { assertTrue("heard " + heard.size(), rms(heard.toByteArray()) > 3000); }
    }
}
