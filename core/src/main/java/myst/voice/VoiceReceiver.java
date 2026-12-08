package myst.voice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import myst.core.FloorControl;
import myst.core.VoicePacket;
import myst.crypto.ChannelCrypto;
import myst.crypto.VoiceWire;

/**
 * Decrypts incoming voice packets, enforces one-speaker-at-a-time, reorders audio and hands frames to the player.
 * The speaker is identified only by the burst id: with a shared channel key there is no per-person identity,
 * so the UI can say "someone is speaking", not who. Nothing is stored: frames are passed on and forgotten.
 * Call {@link #tick()} every ~20 ms from the audio/UI thread. Not thread-safe.
 */
public final class VoiceReceiver {
    public interface Listener {
        void onBurstStart(String burstId);
        /** Encoded audio frames in playback order. */
        void onFrames(String burstId, VoicePacket.Codec codec, List<byte[]> frames);
        void onBurstEnd(String burstId, int lostPackets);
    }

    private static final class Burst {
        final String id; final JitterBuffer jitter; VoicePacket.Codec codec; long lastPacketMs; boolean announced;
        Burst(String id, JitterBuffer j, long now) { this.id = id; jitter = j; lastPacketMs = now; }
    }

    private static final long IDLE_CLOSE_MS = 2_000;
    private static final int MAX_BURSTS = 8;

    private final ChannelCrypto crypto;
    private final FloorControl floor;
    private final LongSupplier clock;
    private final Listener listener;
    private final Map<String, Burst> bursts = new HashMap<>();
    private final Set<String> ignored = new HashSet<>();   // our own bursts
    private final int prebuffer; private final long prebufferWaitMs, gapTimeoutMs;

    public int rejectedForged, rejectedBusy;

    public VoiceReceiver(ChannelCrypto crypto, FloorControl floor, LongSupplier clockMs, Listener listener,
                         int prebufferPackets, long prebufferWaitMs, long gapTimeoutMs) {
        this.crypto = crypto; this.floor = floor; this.clock = clockMs; this.listener = listener;
        this.prebuffer = prebufferPackets; this.prebufferWaitMs = prebufferWaitMs; this.gapTimeoutMs = gapTimeoutMs;
    }

    public void ignoreBurst(byte[] burstId) { if (burstId != null) ignored.add(hex(burstId)); }

    public void onWire(byte[] wire) {
        byte[] plain = VoiceWire.open(crypto, wire);
        if (plain == null) { rejectedForged++; return; }
        VoicePacket p = VoicePacket.decode(plain);
        if (p == null) { rejectedForged++; return; }
        String id = hex(p.burstId);
        if (ignored.contains(id)) return;
        long now = clock.getAsLong();

        Burst b = bursts.get(id);
        if (b == null) {
            // Only one burst may hold the floor: first speaker wins, later simultaneous speakers are dropped.
            if (!floor.onPacketHeard(id)) { rejectedBusy++; return; }
            if (bursts.size() >= MAX_BURSTS) return;
            b = new Burst(id, new JitterBuffer(clock, prebuffer, prebufferWaitMs, gapTimeoutMs, 128), now);
            bursts.put(id, b);
        } else if (!floor.onPacketHeard(id)) { rejectedBusy++; return; }
        b.lastPacketMs = now;

        if (p instanceof VoicePacket.Start) {
            b.codec = ((VoicePacket.Start) p).codec;
            b.jitter.push(p.seq, null);
        } else if (p instanceof VoicePacket.Data) {
            b.jitter.push(p.seq, ((VoicePacket.Data) p).frames);
        } else {
            b.jitter.push(p.seq, null);
            b.jitter.markEnd(p.seq);
        }
    }

    public void tick() {
        long now = clock.getAsLong();
        List<String> done = new ArrayList<>();
        for (Burst b : bursts.values()) {
            List<byte[]> frames = b.jitter.drain();
            // Can't decode audio until we know the codec (the START or a repeat of it must have arrived).
            if (b.codec != null && !frames.isEmpty()) {
                if (!b.announced) { b.announced = true; listener.onBurstStart(b.id); }
                listener.onFrames(b.id, b.codec, frames);
            }
            if (b.jitter.finished() || now - b.lastPacketMs > IDLE_CLOSE_MS) done.add(b.id);
        }
        for (String id : done) {
            Burst b = bursts.remove(id);
            if (b.announced) listener.onBurstEnd(id, b.jitter.lost);
            floor.onBurstEnded(id);
        }
    }

    /** Panic wipe. */
    public void wipe() { bursts.clear(); ignored.clear(); }

    private static String hex(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
}
