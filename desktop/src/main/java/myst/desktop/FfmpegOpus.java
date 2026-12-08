package myst.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Plays raw Opus packets (what the Android app sends on phones with Android 10+) through the system's ffmpeg.
 * Raw Opus packets are wrapped in a minimal Ogg stream on the fly, because ffmpeg needs a container to read them.
 * The phone labels these frames as AAC, so {@link #looksLikeOpus} tells the two apart by their first byte.
 */
public final class FfmpegOpus {
    private FfmpegOpus() {}

    private static final int SERIAL = 0x4D595354;
    private static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int j = 0; j < 8; j++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04C11DB7 : r << 1;
            CRC[i] = r;
        }
    }

    /** Opus TOC byte: config(5 bits) | stereo(1) | frame-count code(2). AAC raw frames from ffmpeg start 0xDE/0x21 etc. */
    static boolean looksLikeOpus(byte[] f) {
        if (f == null || f.length < 2) return false;
        if (f.length >= 8 && (new String(f, 0, 8, StandardCharsets.ISO_8859_1).equals("OpusHead") || new String(f, 0, 8, StandardCharsets.ISO_8859_1).equals("OpusTags"))) return true;
        int b0 = f[0] & 0xFF;
        return b0 >= 0x40 && (b0 & 0x07) == 0 && tocSamples48k(f) > 0;     // mono, one frame per packet
    }

    /** Samples at 48 kHz in this packet, or 0 if the TOC is not valid. */
    static int tocSamples48k(byte[] p) {
        if (p == null || p.length < 1) return 0;
        int toc = p[0] & 0xFF, config = toc >> 3, code = toc & 3;
        int frame;                                                           // in 1/10 ms units *? use samples directly
        if (config < 12) frame = new int[] {480, 960, 1920, 2880}[config & 3];          // SILK
        else if (config < 16) frame = (config & 1) == 0 ? 480 : 960;                    // hybrid 10/20 ms
        else frame = new int[] {120, 240, 480, 960}[config & 3];                        // CELT
        int n = code == 0 ? 1 : code == 3 ? (p.length > 1 ? (p[1] & 0x3F) : 0) : 2;
        return frame * n;
    }

    static byte[] page(int type, long granule, int seqNo, byte[] packet) {
        int segs = packet.length / 255 + 1;
        byte[] out = new byte[27 + segs + packet.length];
        out[0] = 'O'; out[1] = 'g'; out[2] = 'g'; out[3] = 'S';
        out[5] = (byte) type;
        for (int i = 0; i < 8; i++) out[6 + i] = (byte) (granule >>> (8 * i));
        for (int i = 0; i < 4; i++) { out[14 + i] = (byte) (SERIAL >>> (8 * i)); out[18 + i] = (byte) (seqNo >>> (8 * i)); }
        out[26] = (byte) segs;
        int rest = packet.length;
        for (int i = 0; i < segs; i++) { out[27 + i] = (byte) Math.min(255, rest); rest -= 255; }
        if (packet.length % 255 == 0) out[27 + segs - 1] = 0;
        System.arraycopy(packet, 0, out, 27 + segs, packet.length);
        int crc = 0;
        for (byte b : out) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ (b & 0xFF)) & 0xFF];
        for (int i = 0; i < 4; i++) out[22 + i] = (byte) (crc >>> (8 * i));
        return out;
    }

    static byte[] opusHead() {
        byte[] h = new byte[19];
        System.arraycopy("OpusHead".getBytes(StandardCharsets.US_ASCII), 0, h, 0, 8);
        h[8] = 1; h[9] = 1;                                                  // version, mono
        h[12] = (byte) 0x80; h[13] = 0x3E;                                   // input rate 16000
        return h;
    }

    static byte[] opusTags() {
        byte[] v = "myst".getBytes(StandardCharsets.US_ASCII);
        byte[] t = new byte[8 + 4 + v.length + 4];
        System.arraycopy("OpusTags".getBytes(StandardCharsets.US_ASCII), 0, t, 0, 8);
        t[8] = (byte) v.length; System.arraycopy(v, 0, t, 12, v.length);
        return t;
    }

    /** Takes raw Opus packets, calls onPcm with 16-bit little-endian 16 kHz mono PCM as it comes out. */
    public static final class Decoder {
        private final Process proc; private final OutputStream stdin; private final Thread reader;
        private int seq = 2; private long granule;

        public Decoder(Consumer<byte[]> onPcm) throws IOException {
            proc = new ProcessBuilder(FfmpegAac.ffmpeg(), "-hide_banner", "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay",
                "-probesize", "32", "-analyzeduration", "0", "-f", "ogg", "-i", "pipe:0", "-f", "s16le", "-ar", "16000", "-ac", "1",
                "pipe:1").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            stdin = proc.getOutputStream();
            reader = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    byte[] buf = new byte[2048]; int n;
                    while ((n = in.read(buf)) > 0) onPcm.accept(Arrays.copyOf(buf, n));
                } catch (IOException e) { /* closed */ }
            }, "myst-opus-dec");
            reader.setDaemon(true); reader.start();
            stdin.write(page(2, 0, 0, opusHead()));
            stdin.write(page(0, 0, 1, opusTags()));
            stdin.flush();
        }

        public boolean alive() { return proc.isAlive(); }

        public void write(byte[] packet) throws IOException {
            int s = tocSamples48k(packet);
            if (s <= 0) return;
            granule += s;
            stdin.write(page(0, granule, seq++, packet)); stdin.flush();
        }

        public void close() { try { stdin.close(); } catch (IOException ignored) { } proc.destroy(); }
    }

    /** For tests: decode a list of raw packets to PCM synchronously. */
    static byte[] decodeAll(List<byte[]> packets) throws Exception {
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        Decoder d = new Decoder(b -> { synchronized (pcm) { pcm.write(b, 0, b.length); } });
        for (byte[] p : packets) d.write(p);
        d.stdin.close();
        d.reader.join(3000);
        d.proc.destroy();
        synchronized (pcm) { return pcm.toByteArray(); }
    }
}
