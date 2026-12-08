package myst.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Chat payloads: [msgId 8][sentAtMs 8][utf8 text], sealed with {@link ChannelCrypto#sealText}.
 * Receivers reject: bad authentication, text over {@link #MAX_BYTES}, messages older than the 15-minute
 * lifetime, messages stamped more than 15 minutes in the future, and any message id already seen
 * (so a captured message cannot be replayed after the recipient has read and deleted it).
 * Clock skew between phones larger than 15 minutes will make messages be dropped; that is by design.
 */
public final class SecureText {
    public static final int MAX_BYTES = 1024;
    public static final long LIFETIME_MS = 15 * 60 * 1000L;
    private static final SecureRandom RNG = new SecureRandom();

    public static final class Received {
        public final String id;
        public final String text;
        public final long sentAtMs;
        Received(String id, String text, long sentAtMs) { this.id = id; this.text = text; this.sentAtMs = sentAtMs; }
    }

    private final ChannelCrypto crypto;
    private final LongSupplier clock;
    private final Map<String, Long> seen = new LinkedHashMap<>(); // id -> time first seen

    public SecureText(ChannelCrypto crypto, LongSupplier clockMs) { this.crypto = crypto; this.clock = clockMs; }

    /** Sealed frame plus the message id (hex), so the sender can match receipts to it. */
    public static final class Sealed {
        public final String id; public final byte[] frame;
        Sealed(String id, byte[] frame) { this.id = id; this.frame = frame; }
    }

    public byte[] seal(String text) { return sealWithId(text).frame; }

    public Sealed sealWithId(String text) {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        if (t.length == 0 || t.length > MAX_BYTES) throw new IllegalArgumentException("text must be 1.." + MAX_BYTES + " bytes");
        byte[] id = new byte[8]; RNG.nextBytes(id);
        ByteBuffer b = ByteBuffer.allocate(16 + t.length);
        b.put(id).putLong(clock.getAsLong()).put(t);
        return new Sealed(Hex2.of(id), crypto.sealText(b.array()));
    }

    /** Returns null if the message is invalid, stale, from the future, or a replay. */
    public synchronized Received open(byte[] sealed) {
        byte[] p = crypto.openText(sealed);
        if (p == null || p.length < 17 || p.length > 16 + MAX_BYTES) return null;
        ByteBuffer b = ByteBuffer.wrap(p);
        byte[] id = new byte[8]; b.get(id);
        long sentAt = b.getLong();
        long now = clock.getAsLong();
        if (now - sentAt >= LIFETIME_MS || sentAt - now > LIFETIME_MS) return null;
        String idHex = Hex2.of(id);
        prune(now);
        if (seen.containsKey(idHex)) return null;
        byte[] t = new byte[p.length - 16]; b.get(t);
        seen.put(idHex, now);
        return new Received(idHex, new String(t, StandardCharsets.UTF_8), sentAt);
    }

    private void prune(long now) {
        Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
        while (it.hasNext()) { if (now - it.next().getValue() > 2 * LIFETIME_MS) it.remove(); else break; }
    }

    /** Panic wipe of replay memory. */
    public synchronized void wipe() { seen.clear(); }

    private static final class Hex2 {
        static String of(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
    }
}
