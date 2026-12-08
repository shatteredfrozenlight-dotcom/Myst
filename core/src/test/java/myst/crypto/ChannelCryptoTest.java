package myst.crypto;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class ChannelCryptoTest {
    @Test public void hkdfMatchesRfc5869TestCase1() {
        byte[] ikm = new byte[22]; Arrays.fill(ikm, (byte) 0x0b);
        byte[] salt = Hex.of("000102030405060708090a0b0c");
        byte[] info = Hex.of("f0f1f2f3f4f5f6f7f8f9");
        // RFC 5869 A.1: first 32 bytes of OKM
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf", Hex.of(Hkdf.derive32(ikm, salt, info)));
    }

    @Test public void chachaPolyMatchesRfc8439Vector() {
        // RFC 8439 2.8.2 uses a 96-bit nonce 07000000 4041424344454647; Noise nonce n puts n little-endian in bytes 4..11,
        // so that vector is not expressible here. Instead check the Noise cipher against the noise-c vector (NoiseVectorTest)
        // and verify round trip + tamper behaviour of the wrapper.
        byte[] key = new byte[32]; Arrays.fill(key, (byte) 7);
        byte[] ct = Aead.seal(key, 5, "ad".getBytes(), "hello".getBytes());
        assertArrayEquals("hello".getBytes(), Aead.open(key, 5, "ad".getBytes(), ct));
        assertNull(Aead.open(key, 6, "ad".getBytes(), ct));
        assertNull(Aead.open(key, 5, "AD".getBytes(), ct));
    }

    @Test public void voiceRoundTrip() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] id = ChannelCrypto.newBurstId();
        byte[] frames = new byte[120]; new java.util.Random(1).nextBytes(frames);
        byte[] sealed = c.sealVoice(id, 42, 0, frames);
        assertEquals(frames.length + 16, sealed.length);
        assertArrayEquals(frames, c.openVoice(id, 42, 0, sealed));
    }

    @Test public void voiceBoundToBurstAndSeq() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] id = ChannelCrypto.newBurstId(), other = ChannelCrypto.newBurstId();
        byte[] sealed = c.sealVoice(id, 1, 0, "audio".getBytes());
        assertNull(c.openVoice(id, 2, 0, sealed));
        assertNull(c.openVoice(other, 1, 0, sealed));
    }

    @Test public void voiceWithWrongKeyOrTamperFails() {
        ChannelCrypto a = new ChannelCrypto(ChannelCrypto.generateKey()), b = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] id = ChannelCrypto.newBurstId();
        byte[] sealed = a.sealVoice(id, 0, 0, "audio".getBytes());
        assertNull(b.openVoice(id, 0, 0, sealed));
        for (int i = 0; i < sealed.length; i++) { byte[] t = sealed.clone(); t[i] ^= 1; assertNull(a.openVoice(id, 0, 0, t)); }
        assertNull(a.openVoice(id, 0, 0, new byte[3]));
        assertNull(a.openVoice(new byte[3], 0, 0, sealed));
    }

    @Test public void voiceSequenceWrapAroundDoesNotReuseNonce() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] id = ChannelCrypto.newBurstId();
        byte[] p = "same".getBytes();
        // Compare ciphertext bodies only (tags differ anyway through the AD): equal bodies would mean keystream reuse.
        byte[] a = c.sealVoice(id, 0, 0, p), b = c.sealVoice(id, 1, 0, p), w = c.sealVoice(id, 65535, 0, p);
        assertFalse("keystream reused across seq", Arrays.equals(Arrays.copyOf(a, p.length), Arrays.copyOf(b, p.length)));
        assertFalse("keystream reused across seq", Arrays.equals(Arrays.copyOf(b, p.length), Arrays.copyOf(w, p.length)));
    }

    @Test public void sequenceNumbersNeverWrap() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] id = ChannelCrypto.newBurstId();
        try { c.sealVoice(id, 65536, 0, new byte[1]); fail(); } catch (IllegalArgumentException expected) { }
        try { c.sealVoice(id, -1, 0, new byte[1]); fail(); } catch (IllegalArgumentException expected) { }
        assertNull(c.openVoice(id, 65536, 0, new byte[40]));
    }

    @Test public void textRoundTripAndFreshSaltEachTime() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] a = c.sealText("hi".getBytes()), b = c.sealText("hi".getBytes());
        assertFalse("same plaintext must not give same ciphertext", Arrays.equals(a, b));
        assertArrayEquals("hi".getBytes(), c.openText(a));
        assertArrayEquals("hi".getBytes(), c.openText(b));
    }

    @Test public void textWrongKeyTamperTruncationFail() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey()), d = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] s = c.sealText("secret".getBytes());
        assertNull(d.openText(s));
        for (int i = 0; i < s.length; i++) { byte[] t = s.clone(); t[i] ^= 1; assertNull("flip " + i, c.openText(t)); }
        assertNull(c.openText(Arrays.copyOf(s, s.length - 1)));
        assertNull(c.openText(new byte[0]));
        assertNull(c.openText(null));
    }

    @Test public void inviteRoundTripAndRejectsGarbage() {
        byte[] k = ChannelCrypto.generateKey();
        ChannelInvite inv = ChannelInvite.decode(ChannelInvite.encode("Hike crew ☂", k));
        assertNotNull(inv);
        assertEquals("Hike crew ☂", inv.name);
        assertArrayEquals(k, inv.key);
        assertNull(ChannelInvite.decode("http://example.com"));
        assertNull(ChannelInvite.decode("myst://join/AAAA?n=eA"));
        assertNull(ChannelInvite.decode("myst://join/!!!?n=eA"));
        assertNull(ChannelInvite.decode(null));
    }

    @Test public void channelKeyCanBeDeliveredOverNoiseSession() throws Exception {
        NoiseTransport[] t = NoiseHandshakeTest.connect(MystIdentity.generate(), MystIdentity.generate());
        byte[] key = ChannelCrypto.generateKey();
        byte[] delivered = t[1].decrypt(t[0].encrypt(key, "channel-key".getBytes()), "channel-key".getBytes());
        assertArrayEquals(key, delivered);
        byte[] id = ChannelCrypto.newBurstId();
        byte[] sealed = new ChannelCrypto(key).sealVoice(id, 0, 0, "voice".getBytes());
        assertArrayEquals("voice".getBytes(), new ChannelCrypto(delivered).openVoice(id, 0, 0, sealed));
    }

    @Test public void fingerprintFormat() {
        MystIdentity id = MystIdentity.generate();
        assertEquals(64, id.fingerprint().length());
        assertEquals(8 * 4 + 7, MystIdentity.pretty(id.fingerprint()).length());
    }
}
