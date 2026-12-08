package myst.crypto;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import myst.noise.southernstorm.protocol.HandshakeState;

/**
 * One-shot message from one identity to another using the standard Noise_X handshake
 * (Noise_X_25519_ChaChaPoly_SHA256): the sender is authenticated by their static key, the payload is
 * encrypted to the recipient's static key, and only the recipient can open it. Used to hand out a new
 * channel key after a member is removed, so the removed member (who has the old key but not a recipient
 * identity key) learns nothing. Frame on the wire: [recipientTag 8][noise message].
 */
public final class KeyDrop {
    public static final String PROTOCOL = "Noise_X_25519_ChaChaPoly_SHA256";
    private static final byte[] PROLOGUE = "myst-keydrop-v1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    public static final int MAX_PAYLOAD = 1024;

    public static final class Opened {
        public final byte[] senderPub;
        public final byte[] payload;
        Opened(byte[] senderPub, byte[] payload) { this.senderPub = senderPub; this.payload = payload; }
    }

    private KeyDrop() {}

    /** First 8 bytes of SHA-256(publicKey): lets a phone skip frames meant for someone else without trying to decrypt. */
    public static byte[] tag(byte[] pub) {
        try { return Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(pub), 8); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public static byte[] seal(MystIdentity sender, byte[] recipientPub, byte[] payload) {
        if (payload.length > MAX_PAYLOAD) throw new IllegalArgumentException("payload too large");
        try {
            HandshakeState hs = new HandshakeState(PROTOCOL, HandshakeState.INITIATOR);
            hs.getLocalKeyPair().copyFrom(sender.dh());
            hs.getRemotePublicKey().setPublicKey(recipientPub, 0);
            hs.setPrologue(PROLOGUE, 0, PROLOGUE.length);
            hs.start();
            byte[] buf = new byte[payload.length + 200];
            int n = hs.writeMessage(buf, 0, payload, 0, payload.length);
            hs.destroy();
            byte[] tag = tag(recipientPub);
            byte[] out = new byte[8 + n];
            System.arraycopy(tag, 0, out, 0, 8);
            System.arraycopy(buf, 0, out, 8, n);
            return out;
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    /** True if this frame is addressed to the given identity (cheap check before opening). */
    public static boolean isFor(MystIdentity me, byte[] frame) {
        return frame != null && frame.length > 8 && Arrays.equals(Arrays.copyOf(frame, 8), tag(me.publicKey()));
    }

    /** Returns null if the frame is not for us, is damaged, or was tampered with. */
    public static Opened open(MystIdentity me, byte[] frame) {
        if (!isFor(me, frame) || frame.length > 8 + MAX_PAYLOAD + 200) return null;
        try {
            HandshakeState hs = new HandshakeState(PROTOCOL, HandshakeState.RESPONDER);
            hs.getLocalKeyPair().copyFrom(me.dh());
            hs.setPrologue(PROLOGUE, 0, PROLOGUE.length);
            hs.start();
            byte[] out = new byte[frame.length];
            int n = hs.readMessage(frame, 8, frame.length - 8, out, 0);
            byte[] sender = new byte[32];
            hs.getRemotePublicKey().getPublicKey(sender, 0);
            hs.destroy();
            return new Opened(sender, Arrays.copyOf(out, n));
        } catch (GeneralSecurityException | RuntimeException e) { return null; }
    }
}
