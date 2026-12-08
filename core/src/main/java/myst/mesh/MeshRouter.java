package myst.mesh;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.LongSupplier;
import myst.core.Transport;

/**
 * Multi-hop relay over one or more {@link Transport}s: controlled flooding.
 *
 * Envelope (the only cleartext the mesh needs; payloads are already end-to-end encrypted):
 *   [type u8][ttl u8][packetId 8][payload...]
 * - Each packet is delivered locally at most once (duplicate suppression by packetId).
 * - Relayed with ttl-1 to every neighbour except the one it came from, after a small random delay
 *   (reduces radio collisions and blurs timing correlation).
 * - Incoming ttl is clamped to {@link #MAX_TTL}; a per-neighbour, per-type token bucket bounds how much
 *   one misbehaving neighbour can make us transmit.
 * - Voice uses a small ttl and a tiny relay jitter: stale audio is worse than dropped audio.
 *
 * Honest limits: type and ttl are NOT authenticated (an on-path attacker can lower a ttl to suppress
 * a packet; raising it is capped). The dedupe table is bounded, so a flood larger than its capacity could
 * let an old packet be accepted again (chat additionally rejects stale/duplicate ids one layer up).
 * Not thread-safe: call from one thread (the transports' callback thread / a single executor).
 */
public final class MeshRouter {
    public static final int TYPE_CHAT = 1, TYPE_VOICE = 2, TYPE_RECEIPT = 3, TYPE_KEYDROP = 4, TYPE_JOIN = 5;
    private static boolean validType(int t) { return t >= TYPE_CHAT && t <= TYPE_JOIN; }
    public static final int HEADER = 10;
    public static final int MAX_TTL = 7, CHAT_TTL = 7, VOICE_TTL = 3;
    public static final int MAX_PAYLOAD = 4096;
    static final int DEDUPE_CAPACITY = 8192;
    static final long CHAT_DEDUPE_MS = 20 * 60 * 1000L, VOICE_DEDUPE_MS = 30 * 1000L;

    public interface Scheduler { void schedule(long delayMs, Runnable r); }
    public interface Listener { void onPacket(int type, byte[] payload, String fromPeer); }

    private static final class Link {
        final Transport transport; final int index;
        Link(Transport t, int i) { transport = t; index = i; }
    }

    private static final class Bucket {
        double tokens; long last;
        Bucket(double tokens, long last) { this.tokens = tokens; this.last = last; }
    }

    private final List<Transport> transports;
    private final LongSupplier clock;
    private final Scheduler scheduler;
    private final Random rng;
    private final Listener listener;
    private final Map<Long, Long> seen = new LinkedHashMap<>(); // packetId -> expiry
    private final Map<String, Bucket> buckets = new HashMap<>();

    // Counters (for tests and diagnostics; contain no content)
    public int delivered, relayed, droppedDuplicate, droppedMalformed, droppedRateLimit, droppedTtl;

    public MeshRouter(List<Transport> transports, LongSupplier clockMs, Scheduler scheduler, Random rng, Listener listener) {
        this.transports = transports; this.clock = clockMs; this.scheduler = scheduler;
        this.rng = rng == null ? new SecureRandom() : rng; this.listener = listener;
        for (int i = 0; i < transports.size(); i++) {
            final Transport t = transports.get(i);
            final int idx = i;
            t.setReceiver((from, frame) -> onFrame(idx, from, frame));
        }
    }

    /** Send a locally-created packet. Returns false if the payload is empty/too large or the type is unknown. */
    public boolean originate(int type, byte[] payload) {
        if (!validType(type) || payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD) return false;
        byte[] id = new byte[8]; rng.nextBytes(id);
        remember(idOf(id), type);
        byte[] frame = build(type, type == TYPE_VOICE ? VOICE_TTL : CHAT_TTL, id, payload);
        sendToAll(frame, -1, null);
        return true;
    }

    private void onFrame(int linkIndex, String from, byte[] f) {
        if (f == null || f.length <= HEADER || f.length > HEADER + MAX_PAYLOAD) { droppedMalformed++; return; }
        int type = f[0] & 0xFF;
        if (!validType(type)) { droppedMalformed++; return; }
        int ttl = f[1] & 0xFF;
        if (ttl < 1) { droppedTtl++; return; }
        if (ttl > MAX_TTL) ttl = MAX_TTL;
        if (!allow(linkIndex + "/" + from, type)) { droppedRateLimit++; return; }
        long now = clock.getAsLong();
        byte[] id = Arrays.copyOfRange(f, 2, 10);
        long key = idOf(id);
        Long exp = seen.get(key);
        if (exp != null && exp > now) { droppedDuplicate++; return; }
        remember(key, type);

        byte[] payload = Arrays.copyOfRange(f, HEADER, f.length);
        delivered++;
        listener.onPacket(type, payload, from);

        if (ttl > 1) {
            final byte[] out = build(type, ttl - 1, id, payload);
            long delay = type == TYPE_VOICE ? rng.nextInt(9) : rng.nextInt(101);
            final int src = linkIndex; final String srcPeer = from;
            scheduler.schedule(delay, () -> { relayed++; sendToAll(out, src, srcPeer); });
        }
    }

    /**
     * Voice is not sent over slow links (Bluetooth) while a fast link has neighbours: it would swamp the slow link and
     * arrive late. If no fast link has anyone, voice goes over the slow link anyway (degraded but usable).
     * Everything else (chat, receipts, key drops) goes over every link.
     */
    private boolean skipSlowForVoice(int type, Transport t, boolean fastHasPeers) {
        return type == TYPE_VOICE && fastHasPeers && t.caps().approxKbps < myst.core.TransportPolicy.VOICE_MIN_KBPS;
    }

    private boolean fastLinkHasPeers() {
        for (Transport t : transports)
            if (t.isUp() && t.caps().approxKbps >= myst.core.TransportPolicy.VOICE_MIN_KBPS && !t.peers().isEmpty()) return true;
        return false;
    }

    private void sendToAll(byte[] frame, int exceptLink, String exceptPeer) {
        int type = frame[0] & 0xFF;
        boolean fast = type == TYPE_VOICE && fastLinkHasPeers();
        for (int i = 0; i < transports.size(); i++) {
            Transport t = transports.get(i);
            if (!t.isUp() || skipSlowForVoice(type, t, fast)) continue;
            for (String peer : t.peers()) {
                if (i == exceptLink && peer.equals(exceptPeer)) continue;
                t.send(frame, peer);
            }
        }
    }

    private boolean allow(String neighbour, int type) {
        double rate = type == TYPE_VOICE ? 100 : 10, burst = type == TYPE_VOICE ? 200 : 20;
        long now = clock.getAsLong();
        String k = neighbour + "#" + type;
        Bucket b = buckets.get(k);
        if (b == null) {
            if (buckets.size() > 1024) buckets.clear(); // bound memory; a reset only grants a fresh burst
            b = new Bucket(burst, now); buckets.put(k, b);
        }
        b.tokens = Math.min(burst, b.tokens + (now - b.last) * rate / 1000.0);
        b.last = now;
        if (b.tokens < 1) return false;
        b.tokens -= 1;
        return true;
    }

    private void remember(long key, int type) {
        long now = clock.getAsLong();
        Iterator<Map.Entry<Long, Long>> it = seen.entrySet().iterator();
        while (seen.size() >= DEDUPE_CAPACITY && it.hasNext()) { it.next(); it.remove(); }
        seen.remove(key);
        seen.put(key, now + (type == TYPE_VOICE ? VOICE_DEDUPE_MS : CHAT_DEDUPE_MS));
    }

    private static long idOf(byte[] id) {
        long v = 0; for (int i = 0; i < 8; i++) v = (v << 8) | (id[i] & 0xFF); return v;
    }

    private static byte[] build(int type, int ttl, byte[] id, byte[] payload) {
        byte[] f = new byte[HEADER + payload.length];
        f[0] = (byte) type; f[1] = (byte) ttl;
        System.arraycopy(id, 0, f, 2, 8);
        System.arraycopy(payload, 0, f, HEADER, payload.length);
        return f;
    }

    /** Panic wipe of routing memory. */
    public void wipe() { seen.clear(); buckets.clear(); }
}
