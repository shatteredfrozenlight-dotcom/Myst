package myst.crypto;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import myst.noise.southernstorm.protocol.DHState;
import myst.noise.southernstorm.protocol.Noise;

/**
 * Long-term identity: an X25519 static key pair. The public key's SHA-256 is the fingerprint
 * (shown as text and QR, verified in person). There are no accounts, phone numbers or emails.
 * Storing the private key (e.g. wrapped by the Android Keystore) is the app layer's job.
 */
public final class MystIdentity {
    private final DHState dh;

    private MystIdentity(DHState dh) { this.dh = dh; }

    public static MystIdentity generate() {
        try {
            DHState d = Noise.createDH("25519");
            d.generateKeyPair();
            return new MystIdentity(d);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public static MystIdentity fromPrivate(byte[] priv32) {
        if (priv32 == null || priv32.length != 32) throw new IllegalArgumentException("need 32 bytes");
        try {
            DHState d = Noise.createDH("25519");
            d.setPrivateKey(priv32, 0);
            return new MystIdentity(d);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    DHState dh() { return dh; }

    public byte[] publicKey() { byte[] p = new byte[32]; dh.getPublicKey(p, 0); return p; }

    /** Caller must protect and zero this. */
    public byte[] exportPrivate() { byte[] p = new byte[32]; dh.getPrivateKey(p, 0); return p; }

    public String fingerprint() { return fingerprintOf(publicKey()); }

    public static String fingerprintOf(byte[] publicKey) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(publicKey);
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Readable form for comparing in person: first 16 bytes in groups of 4 hex chars. */
    public static String pretty(String fingerprintHex) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 32 && i + 4 <= fingerprintHex.length(); i += 4) {
            if (i > 0) sb.append(' ');
            sb.append(fingerprintHex, i, i + 4);
        }
        return sb.toString();
    }

    /** Panic wipe. The object is unusable afterwards. */
    public void destroy() { dh.destroy(); }
}
