package myst.crypto;

import java.nio.ByteBuffer;
import java.util.Arrays;
import myst.noise.southernstorm.protocol.CipherState;
import myst.noise.southernstorm.protocol.CipherStatePair;

/**
 * Post-handshake secure channel with one peer. Each message carries an explicit 8-byte nonce so
 * packets may arrive out of order or be lost (mesh relays reorder); a 64-packet sliding window
 * rejects replays and anything too old. Wire format: [nonce: u64 BE][ciphertext||tag].
 */
public final class NoiseTransport {
    private static final int WINDOW = 64;

    private final CipherState send;
    private final CipherState recv;
    private final byte[] remoteStatic;
    private final byte[] handshakeHash;
    private long sendCounter = 0;
    private long highest = -1;
    private long seenMask = 0; // bit i set => (highest - i) already accepted

    NoiseTransport(CipherStatePair pair, byte[] remoteStatic, byte[] handshakeHash) {
        this.send = pair.getSender();
        this.recv = pair.getReceiver();
        this.remoteStatic = remoteStatic;
        this.handshakeHash = handshakeHash;
    }

    public byte[] remotePublicKey() { return remoteStatic.clone(); }
    public String remoteFingerprint() { return MystIdentity.fingerprintOf(remoteStatic); }
    /** Public channel-binding value, identical on both sides. NOT secret. */
    public byte[] handshakeHash() { return handshakeHash.clone(); }

    public synchronized byte[] encrypt(byte[] plaintext, byte[] ad) {
        if (sendCounter == Long.MAX_VALUE) throw new IllegalStateException("nonce exhausted; rehandshake");
        long n = sendCounter++;
        try {
            send.setNonce(n);
            byte[] a = ad == null ? new byte[0] : ad;
            byte[] out = new byte[8 + plaintext.length + send.getMACLength()];
            ByteBuffer.wrap(out).putLong(n);
            send.encryptWithAd(a, plaintext, 0, out, 8, plaintext.length);
            return out;
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    /** Returns the plaintext, or null if authentication fails or the packet is a replay / too old. */
    public synchronized byte[] decrypt(byte[] packet, byte[] ad) {
        if (packet == null || packet.length < 8 + recv.getMACLength()) return null;
        long n = ByteBuffer.wrap(packet, 0, 8).getLong();
        if (n < 0) return null;
        if (!windowAllows(n)) return null;
        try {
            recv.setNonce(n);
            byte[] a = ad == null ? new byte[0] : ad;
            int ctLen = packet.length - 8;
            byte[] out = new byte[ctLen - recv.getMACLength()];
            int len = recv.decryptWithAd(a, packet, 8, out, 0, ctLen);
            markSeen(n); // only after authentication succeeds
            return len == out.length ? out : Arrays.copyOf(out, len);
        } catch (java.security.GeneralSecurityException | RuntimeException e) { return null; }
    }

    private boolean windowAllows(long n) {
        if (n > highest) return true;
        long off = highest - n;
        if (off >= WINDOW) return false;
        return (seenMask & (1L << off)) == 0;
    }

    private void markSeen(long n) {
        if (n > highest) {
            long shift = highest < 0 ? WINDOW : n - highest;
            seenMask = shift >= WINDOW ? 0 : seenMask << shift;
            seenMask |= 1L;
            highest = n;
        } else {
            seenMask |= 1L << (highest - n);
        }
    }

    /** Panic wipe: destroys session keys. */
    public synchronized void destroy() { send.destroy(); recv.destroy(); Arrays.fill(handshakeHash, (byte) 0); }
}
