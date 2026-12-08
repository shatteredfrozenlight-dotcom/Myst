package myst.desktop;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import myst.audio.AdpcmCodec;
import myst.core.VoicePacket;
import myst.session.Ports;

/**
 * Microphone and speaker for the desktop: 16 kHz mono 16-bit PCM through javax.sound, encoded as AAC (via ffmpeg, to talk
 * with phones) or ADPCM. Nothing is written to disk. Playback stops its helper threads after a few idle seconds.
 */
public final class AudioIo implements Ports.Audio {
    /** Raw PCM endpoints, replaceable in tests. */
    public interface PcmIn { int read(byte[] buf) throws IOException; void close(); }
    public interface PcmOut { void write(byte[] buf, int len); void close(); }
    public interface Devices { PcmIn openMic() throws IOException; PcmOut openSpeaker() throws IOException; }

    static final AudioFormat FORMAT = new AudioFormat(16000f, 16, 1, true, false);
    private static final int CHUNK = AdpcmCodec.SAMPLES_PER_FRAME * 2;      // 20 ms

    private final boolean aac;
    private final Devices devices;
    private volatile boolean capturing;
    private Thread captureThread;
    private final BlockingQueue<Object[]> playQueue = new LinkedBlockingQueue<>();
    private Thread playThread;
    private volatile boolean shutdown;

    public AudioIo(boolean useAac) { this(useAac, systemDevices()); }
    public AudioIo(boolean useAac, Devices devices) { this.aac = useAac; this.devices = devices; }

    public VoicePacket.Codec sendCodec() { return aac ? VoicePacket.Codec.AAC_LC_16K_MONO : VoicePacket.Codec.ADPCM_16K_MONO; }

    // ---------- capture ----------
    @Override public synchronized boolean startCapture(Consumer<byte[]> onFrame) {
        if (capturing) return false;
        final PcmIn mic;
        try { mic = devices.openMic(); } catch (IOException e) { return false; }
        final FfmpegAac.Encoder enc;
        try { enc = aac ? new FfmpegAac.Encoder(onFrame) : null; }
        catch (IOException e) { mic.close(); return false; }
        capturing = true;
        captureThread = new Thread(() -> {
            byte[] buf = new byte[CHUNK];
            try {
                while (capturing) {
                    int n = mic.read(buf);
                    if (n < 0) break;
                    if (n != CHUNK) continue;
                    if (enc != null) enc.write(buf, n);
                    else {
                        short[] s = new short[AdpcmCodec.SAMPLES_PER_FRAME];
                        for (int i = 0; i < s.length; i++) s[i] = (short) ((buf[2 * i] & 0xFF) | (buf[2 * i + 1] << 8));
                        onFrame.accept(AdpcmCodec.encode(s));
                    }
                }
            } catch (IOException e) { /* mic or encoder went away */ }
            finally { mic.close(); if (enc != null) enc.finish(); }
        }, "myst-capture");
        captureThread.setDaemon(true);
        captureThread.start();
        return true;
    }

    @Override public void stopCapture() {
        Thread t;
        synchronized (this) { capturing = false; t = captureThread; captureThread = null; }
        if (t != null) try { t.join(3000); } catch (InterruptedException ignored) { }
    }

    // ---------- playback ----------
    @Override public void play(VoicePacket.Codec codec, List<byte[]> frames) {
        if (shutdown || frames.isEmpty()) return;
        playQueue.add(new Object[] {codec, new ArrayList<>(frames)});
        ensurePlayThread();
    }

    private synchronized void ensurePlayThread() {
        if (playThread != null && playThread.isAlive()) return;
        playThread = new Thread(this::playLoop, "myst-playback");
        playThread.setDaemon(true);
        playThread.start();
    }

    @SuppressWarnings("unchecked")
    private void playLoop() {
        PcmOut spk = null; FfmpegAac.Decoder dec = null; FfmpegOpus.Decoder opus = null;
        try {
            while (!shutdown) {
                Object[] item = playQueue.poll(3, TimeUnit.SECONDS);
                if (item == null) break;                                   // idle: free the speaker and helpers
                if (spk == null) spk = devices.openSpeaker();
                VoicePacket.Codec codec = (VoicePacket.Codec) item[0];
                for (byte[] f : (List<byte[]>) item[1]) {
                    if (codec == VoicePacket.Codec.ADPCM_16K_MONO) {
                        short[] s = AdpcmCodec.decode(f);
                        if (s == null) continue;
                        byte[] pcm = new byte[s.length * 2];
                        for (int i = 0; i < s.length; i++) { pcm[2 * i] = (byte) s[i]; pcm[2 * i + 1] = (byte) (s[i] >> 8); }
                        spk.write(pcm, pcm.length);
                    } else if (codec != null && codec != VoicePacket.Codec.ADPCM_16K_MONO && FfmpegAac.available()) {
                        // The Android app sends Opus on newer phones but labels it AAC, so look at the bytes, not the label.
                        if (codec == VoicePacket.Codec.OPUS_16K_MONO || FfmpegOpus.looksLikeOpus(f)) {
                            if (opus == null || !opus.alive()) { final PcmOut out = spk; opus = new FfmpegOpus.Decoder(b -> out.write(b, b.length)); }
                            opus.write(f);
                        } else if (codec == VoicePacket.Codec.AAC_LC_16K_MONO) {
                            if (dec == null || !dec.alive()) { final PcmOut out = spk; dec = new FfmpegAac.Decoder(b -> out.write(b, b.length)); }
                            dec.write(f);
                        }
                    }                                                       // other codecs: not understood, silently skipped
                }
            }
        } catch (IOException | InterruptedException e) { /* device or helper gone: drop this audio */ }
        finally { if (dec != null) dec.close(); if (opus != null) opus.close(); if (spk != null) spk.close(); }
    }

    @Override public void shutdown() {
        shutdown = true;
        stopCapture();
        playQueue.clear();
    }

    // ---------- real devices ----------
    static Devices systemDevices() {
        return new Devices() {
            @Override public PcmIn openMic() throws IOException {
                try {
                    TargetDataLine line = (TargetDataLine) AudioSystem.getLine(new DataLine.Info(TargetDataLine.class, FORMAT));
                    line.open(FORMAT, CHUNK * 8);
                    line.start();
                    return new PcmIn() {
                        @Override public int read(byte[] buf) { return line.read(buf, 0, buf.length); }
                        @Override public void close() { line.stop(); line.close(); }
                    };
                } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) { throw new IOException("no microphone: " + e.getMessage()); }
            }
            @Override public PcmOut openSpeaker() throws IOException {
                try {
                    SourceDataLine line = (SourceDataLine) AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, FORMAT));
                    line.open(FORMAT, CHUNK * 10);
                    line.start();
                    return new PcmOut() {
                        @Override public void write(byte[] buf, int len) { line.write(buf, 0, len); }
                        @Override public void close() { line.drain(); line.stop(); line.close(); }
                    };
                } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) { throw new IOException("no speaker: " + e.getMessage()); }
            }
        };
    }
}
