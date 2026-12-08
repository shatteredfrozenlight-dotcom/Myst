package myst.crypto;

import java.nio.ByteBuffer;

/**
 * Delivery receipts, sealed with the channel key like chat: [kind 1][refId 8][atMs 8].
 * RECEIVED: the message reached a phone. READ: it was shown on screen. HEARD: a voice burst was played.
 * refId is the chat message id or the voice burst id. A channel member can forge a receipt (same as chat).
 */
public final class Receipt {
    public static final int RECEIVED = 1, READ = 2, HEARD = 3;

    public final int kind;
    public final String refId;
    public final long atMs;
    private Receipt(int kind, String refId, long atMs) { this.kind = kind; this.refId = refId; this.atMs = atMs; }

    public static byte[] seal(ChannelCrypto c, int kind, byte[] refId8, long nowMs) {
        if (kind < RECEIVED || kind > HEARD || refId8.length != 8) throw new IllegalArgumentException();
        return c.sealText(ByteBuffer.allocate(17).put((byte) kind).put(refId8).putLong(nowMs).array());
    }

    /** Null if invalid. */
    public static Receipt open(ChannelCrypto c, byte[] sealed) {
        byte[] p = c.openText(sealed);
        if (p == null || p.length != 17 || p[0] < RECEIVED || p[0] > HEARD) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < 9; i++) sb.append(String.format("%02x", p[i]));
        return new Receipt(p[0], sb.toString(), ByteBuffer.wrap(p, 9, 8).getLong());
    }
}
