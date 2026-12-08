package myst.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * AAC-LC 16 kHz mono through the system's ffmpeg, so a desktop can talk with the Android app (which sends and plays raw
 * AAC frames, config 0x14 0x08). Java itself cannot encode or decode AAC. If ffmpeg is not installed the desktop falls
 * back to ADPCM, which only other desktops (and phones updated to play it) understand.
 */
public final class FfmpegAac {
    private FfmpegAac() {}

    public static final int SAMPLE_RATE = 16_000;
    private static final int ADTS_HEADER = 7;

    private static volatile Boolean available;

    /** ffmpeg to run: -Dmyst.ffmpeg=path, else <myst.home>/ffmpeg/ffmpeg(.exe) if it ships with the app, else the one on PATH. */
    static String ffmpeg() {
        String p = System.getProperty("myst.ffmpeg");
        if (p != null && !p.isEmpty()) return p;
        String home = System.getProperty("myst.home");
        if (home != null) {
            for (String n : new String[] {"ffmpeg.exe", "ffmpeg"}) {
                java.nio.file.Path c = java.nio.file.Paths.get(home, "ffmpeg", n);
                if (java.nio.file.Files.isRegularFile(c)) return c.toString();
            }
        }
        return "ffmpeg";
    }

    public static boolean available() {
        Boolean a = available;
        if (a == null) {
            try {
                Process p = new ProcessBuilder(ffmpeg(), "-hide_banner", "-version").redirectErrorStream(true).start();
                p.getOutputStream().close();
                p.getInputStream().readAllBytes();
                available = a = p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
            } catch (Exception e) { available = a = false; }
        }
        return a;
    }

    /** Streams PCM in, calls onFrame with each raw AAC frame (ADTS header removed). */
    public static final class Encoder {
        private final Process proc; private final OutputStream stdin; private final Thread reader;

        public Encoder(Consumer<byte[]> onFrame) throws IOException {
            proc = new ProcessBuilder(ffmpeg(), "-hide_banner", "-loglevel", "error",
                "-f", "s16le", "-ar", "16000", "-ac", "1", "-i", "pipe:0", "-c:a", "aac", "-profile:a", "aac_low", "-b:a", "24k",
                "-f", "adts", "-flush_packets", "1", "pipe:1").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            stdin = proc.getOutputStream();
            reader = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    ByteArrayOutputStream pending = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096]; int n;
                    byte[] acc = new byte[0];
                    while ((n = in.read(buf)) > 0) {
                        acc = concat(acc, buf, n);
                        int pos = 0;
                        while (acc.length - pos >= ADTS_HEADER) {
                            if ((acc[pos] & 0xFF) != 0xFF || (acc[pos + 1] & 0xF0) != 0xF0) { pos++; continue; }      // resync
                            int len = ((acc[pos + 3] & 0x03) << 11) | ((acc[pos + 4] & 0xFF) << 3) | ((acc[pos + 5] & 0xE0) >> 5);
                            if (len < ADTS_HEADER + 1) { pos++; continue; }
                            if (acc.length - pos < len) break;
                            int hdr = (acc[pos + 1] & 0x01) == 0 ? 9 : ADTS_HEADER;                                    // CRC present?
                            onFrame.accept(Arrays.copyOfRange(acc, pos + hdr, pos + len));
                            pos += len;
                        }
                        acc = Arrays.copyOfRange(acc, pos, acc.length);
                    }
                } catch (IOException e) { /* closed */ }
            }, "myst-aac-enc");
            reader.setDaemon(true); reader.start();
        }

        public void write(byte[] pcm, int len) throws IOException { stdin.write(pcm, 0, len); stdin.flush(); }

        /** Flush what is left and wait briefly for the last frames. */
        public void finish() {
            try { stdin.close(); } catch (IOException ignored) { }
            try { reader.join(1500); } catch (InterruptedException ignored) { }
            proc.destroy();
        }
    }

    /** Takes raw AAC frames, calls onPcm with 16-bit little-endian PCM as it comes out. */
    public static final class Decoder {
        private final Process proc; private final OutputStream stdin; private final Thread reader;

        public Decoder(Consumer<byte[]> onPcm) throws IOException {
            proc = new ProcessBuilder(ffmpeg(), "-hide_banner", "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay",
                "-probesize", "32", "-analyzeduration", "0", "-f", "aac", "-i", "pipe:0", "-f", "s16le", "-ar", "16000", "-ac", "1",
                "pipe:1").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            stdin = proc.getOutputStream();
            reader = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    byte[] buf = new byte[2048]; int n;
                    while ((n = in.read(buf)) > 0) onPcm.accept(Arrays.copyOf(buf, n));
                } catch (IOException e) { /* closed */ }
            }, "myst-aac-dec");
            reader.setDaemon(true); reader.start();
        }

        public boolean alive() { return proc.isAlive(); }

        public void write(byte[] rawAacFrame) throws IOException { stdin.write(adts(rawAacFrame)); stdin.flush(); }

        public void close() { try { stdin.close(); } catch (IOException ignored) { } proc.destroy(); }
    }

    /** Wrap one raw AAC-LC frame (16 kHz, mono) in a 7-byte ADTS header. */
    static byte[] adts(byte[] raw) {
        int len = raw.length + ADTS_HEADER;
        byte[] out = new byte[len];
        out[0] = (byte) 0xFF; out[1] = (byte) 0xF1;                  // sync, MPEG-4, layer 0, no CRC
        out[2] = (byte) ((1 << 6) | (8 << 2) | 0);                   // profile LC (1), sampling index 8 (16 kHz), channel high bit 0
        out[3] = (byte) ((1 << 6) | ((len >> 11) & 0x03));           // channel config 1 (mono), frame length high bits
        out[4] = (byte) ((len >> 3) & 0xFF);
        out[5] = (byte) (((len & 0x07) << 5) | 0x1F);
        out[6] = (byte) 0xFC;
        System.arraycopy(raw, 0, out, ADTS_HEADER, raw.length);
        return out;
    }

    private static byte[] concat(byte[] a, byte[] b, int n) { byte[] r = Arrays.copyOf(a, a.length + n); System.arraycopy(b, 0, r, a.length, n); return r; }

    /** For tests: decode a list of raw frames to PCM synchronously. */
    static byte[] decodeAll(List<byte[]> frames) throws Exception {
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        Decoder d = new Decoder(b -> { synchronized (pcm) { pcm.write(b, 0, b.length); } });
        for (byte[] f : frames) d.write(f);
        d.stdin.close();
        d.reader.join(3000);
        d.proc.destroy();
        synchronized (pcm) { return pcm.toByteArray(); }
    }

    /** For tests: encode PCM to raw frames synchronously. */
    static List<byte[]> encodeAll(byte[] pcm) throws Exception {
        List<byte[]> frames = new ArrayList<>();
        Encoder e = new Encoder(f -> { synchronized (frames) { frames.add(f); } });
        for (int i = 0; i < pcm.length; i += 640) e.write(pcm, Math.min(640, pcm.length - i));
        e.finish();
        synchronized (frames) { return new ArrayList<>(frames); }
    }
}
