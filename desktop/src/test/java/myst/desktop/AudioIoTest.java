package myst.desktop;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import myst.audio.AdpcmCodec;
import myst.core.VoicePacket;
import org.junit.Test;

public class AudioIoTest {
    /** A microphone that plays a 600 Hz tone for `chunks` 20 ms chunks, then reports end of stream. */
    private static final class ToneMic implements AudioIo.PcmIn {
        int left; long t; boolean closed;
        ToneMic(int chunks) { left = chunks; }
        public int read(byte[] buf) {
            if (left-- <= 0) return -1;
            for (int i = 0; i < buf.length / 2; i++, t++) { short s = (short) (9000 * Math.sin(2 * Math.PI * 600 * t / 16000.0)); buf[2 * i] = (byte) s; buf[2 * i + 1] = (byte) (s >> 8); }
            try { Thread.sleep(2); } catch (InterruptedException e) { }
            return buf.length;
        }
        public void close() { closed = true; }
    }

    private static final class Speaker implements AudioIo.PcmOut {
        final ByteArrayOutputStream got = new ByteArrayOutputStream(); boolean closed;
        public synchronized void write(byte[] b, int len) { got.write(b, 0, len); }
        public void close() { closed = true; }
        synchronized byte[] bytes() { return got.toByteArray(); }
    }

    private static AudioIo.Devices devices(ToneMic mic, Speaker spk) {
        return new AudioIo.Devices() {
            public AudioIo.PcmIn openMic() { return mic; }
            public AudioIo.PcmOut openSpeaker() { return spk; }
        };
    }

    private static double rms(byte[] pcm) { double s = 0; int n = 0; for (int i = 0; i + 1 < pcm.length; i += 2) { short v = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8)); s += (double) v * v; n++; } return Math.sqrt(s / Math.max(n, 1)); }

    private static void waitFor(java.util.function.BooleanSupplier c, long ms) throws Exception { long end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end && !c.getAsBoolean()) Thread.sleep(10); }

    @Test public void adpcmCaptureProducesOneFramePer20msAndPlaybackReproducesTheTone() throws Exception {
        ToneMic mic = new ToneMic(50); Speaker spk = new Speaker();
        AudioIo io = new AudioIo(false, devices(mic, spk));
        assertEquals(VoicePacket.Codec.ADPCM_16K_MONO, io.sendCodec());
        List<byte[]> frames = new CopyOnWriteArrayList<>();
        assertTrue(io.startCapture(frames::add));
        waitFor(() -> frames.size() >= 50, 3000);
        io.stopCapture();
        assertEquals(50, frames.size());
        for (byte[] f : frames) assertEquals(AdpcmCodec.FRAME_BYTES, f.length);
        assertTrue("mic released", mic.closed);
        io.play(VoicePacket.Codec.ADPCM_16K_MONO, frames);
        waitFor(() -> spk.bytes().length >= 50 * 640, 3000);
        assertEquals(50 * 640, spk.bytes().length);
        assertTrue("tone is audible", rms(spk.bytes()) > 5000);
        io.shutdown();
    }

    @Test public void noMicrophoneMeansTheCallerIsToldNo() {
        AudioIo io = new AudioIo(false, new AudioIo.Devices() {
            public AudioIo.PcmIn openMic() throws IOException { throw new IOException("no microphone"); }
            public AudioIo.PcmOut openSpeaker() throws IOException { throw new IOException("no speaker"); }
        });
        assertFalse(io.startCapture(f -> { }));
    }

    @Test public void cannotStartCaptureTwice() throws Exception {
        AudioIo io = new AudioIo(false, devices(new ToneMic(1000), new Speaker()));
        assertTrue(io.startCapture(f -> { }));
        assertFalse(io.startCapture(f -> { }));
        io.stopCapture();
    }

    @Test public void unknownCodecAndCorruptFramesAreSkippedWithoutCrashing() throws Exception {
        Speaker spk = new Speaker();
        AudioIo io = new AudioIo(false, devices(new ToneMic(0), spk));
        io.play(VoicePacket.Codec.OPUS_16K_MONO, Arrays.asList(new byte[10]));
        io.play(VoicePacket.Codec.ADPCM_16K_MONO, Arrays.asList(new byte[3], new byte[AdpcmCodec.FRAME_BYTES]));
        Thread.sleep(300);
        assertEquals("only the one well-formed frame played", 640, spk.bytes().length);
        io.shutdown();
    }

    @Test public void aacCaptureAndPlaybackRoundTripThroughFfmpeg() throws Exception {
        assumeTrue(FfmpegAac.available());
        ToneMic mic = new ToneMic(100); Speaker spk = new Speaker();
        AudioIo io = new AudioIo(true, devices(mic, spk));
        assertEquals(VoicePacket.Codec.AAC_LC_16K_MONO, io.sendCodec());
        List<byte[]> frames = new CopyOnWriteArrayList<>();
        assertTrue(io.startCapture(frames::add));
        waitFor(() -> mic.left <= 0 && mic.closed, 5000);
        io.stopCapture();
        assertTrue("frames: " + frames.size(), frames.size() >= 20);
        io.play(VoicePacket.Codec.AAC_LC_16K_MONO, frames);
        waitFor(() -> spk.bytes().length > 20000, 5000);
        assertTrue("decoded " + spk.bytes().length, spk.bytes().length > 20000);
        assertTrue(rms(spk.bytes()) > 3000);
        io.shutdown();
    }
}
