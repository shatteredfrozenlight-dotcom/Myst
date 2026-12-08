package myst.crypto;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Group/broadcast encryption for a Myst channel, using a 32-byte channel key shared in person
 * (QR invite) or delivered over an authenticated {@link NoiseTransport}.
 *
 * Every message gets its OWN subkey, so a (key, nonce) pair is never reused:
 *  - Voice: subkey = HKDF(channelKey, salt=burstId(8), "myst/voice"); nonce = packet sequence number;
 *           header (burst id, seq, flags) is authenticated. The header already travels in the packet,
 *           so voice adds only the 16-byte tag.
 *  - Text:  subkey = HKDF(channelKey, salt=random 16 bytes, "myst/text"); nonce = 0.
 *           Wire format [salt16][ciphertext||tag].
 * Limits (stated honestly): anyone holding the channel key can read and forge channel traffic, and a
 * leaked key exposes captured past traffic (no forward secrecy). Rotate by issuing a new invite.
 */
public final class ChannelCrypto {
    public static final int KEY_SIZE = 32;
    public static final int BURST_ID_SIZE = 8;
    private static final byte[] INFO_VOICE = "myst/voice".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] INFO_TEXT = "myst/text".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RNG = new SecureRandom();

    private final byte[] key;

    public ChannelCrypto(byte[] channelKey32) {
        if (channelKey32 == null || channelKey32.length != KEY_SIZE) throw new IllegalArgumentException("need 32-byte key");
        this.key = channelKey32.clone();
    }

    public static byte[] generateKey() { byte[] k = new byte[KEY_SIZE]; RNG.nextBytes(k); return k; }
    public static byte[] newBurstId() { byte[] b = new byte[BURST_ID_SIZE]; RNG.nextBytes(b); return b; }

    /** [seq] must be 0..65535. Never wraps: at the limit the caller must start a new burst (new id => new key). */
    public byte[] sealVoice(byte[] burstId, int seq, int flags, byte[] body) {
        checkBurst(burstId);
        if (seq < 0 || seq > 0xFFFF) throw new IllegalArgumentException("seq out of range; start a new burst");
        byte[] sub = Hkdf.derive32(key, burstId, INFO_VOICE);
        try { return Aead.seal(sub, seq & 0xFFFFL, voiceAd(burstId, seq, flags), body); } finally { Arrays.fill(sub, (byte) 0); }
    }

    /** Null if the packet is forged, corrupted, or for a different channel key. */
    public byte[] openVoice(byte[] burstId, int seq, int flags, byte[] sealed) {
        if (burstId == null || burstId.length != BURST_ID_SIZE || seq < 0 || seq > 0xFFFF) return null;
        byte[] sub = Hkdf.derive32(key, burstId, INFO_VOICE);
        try { return Aead.open(sub, seq & 0xFFFFL, voiceAd(burstId, seq, flags), sealed); } finally { Arrays.fill(sub, (byte) 0); }
    }

    public byte[] sealText(byte[] plaintext) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] sub = Hkdf.derive32(key, salt, INFO_TEXT);
        try {
            byte[] ct = Aead.seal(sub, 0, salt, plaintext);
            byte[] out = new byte[16 + ct.length];
            System.arraycopy(salt, 0, out, 0, 16);
            System.arraycopy(ct, 0, out, 16, ct.length);
            return out;
        } finally { Arrays.fill(sub, (byte) 0); }
    }

    public byte[] openText(byte[] sealed) {
        if (sealed == null || sealed.length < 16 + Aead.TAG) return null;
        byte[] salt = Arrays.copyOfRange(sealed, 0, 16);
        byte[] sub = Hkdf.derive32(key, salt, INFO_TEXT);
        try { return Aead.open(sub, 0, salt, Arrays.copyOfRange(sealed, 16, sealed.length)); } finally { Arrays.fill(sub, (byte) 0); }
    }

    public void destroy() { Arrays.fill(key, (byte) 0); }

    /** Authenticated header: burst id, sequence number AND the flags byte (so packet type can't be altered). */
    private static byte[] voiceAd(byte[] burstId, int seq, int flags) {
        byte[] ad = new byte[BURST_ID_SIZE + 3];
        System.arraycopy(burstId, 0, ad, 0, BURST_ID_SIZE);
        ad[8] = (byte) (seq >>> 8); ad[9] = (byte) seq; ad[10] = (byte) flags;
        return ad;
    }
    private static void checkBurst(byte[] b) { if (b == null || b.length != BURST_ID_SIZE) throw new IllegalArgumentException("burstId must be 8 bytes"); }
}
