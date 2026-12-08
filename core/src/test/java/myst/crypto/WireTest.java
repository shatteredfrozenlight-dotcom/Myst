package myst.crypto;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class WireTest {
    private static byte[] packet(byte[] id, int seq, int flags, int bodyLen) {
        byte[] p = new byte[11 + bodyLen];
        System.arraycopy(id, 0, p, 0, 8);
        p[8] = (byte) (seq >>> 8); p[9] = (byte) seq; p[10] = (byte) flags;
        for (int i = 0; i < bodyLen; i++) p[11 + i] = (byte) (i * 7 + 1);
        return p;
    }

    @Test public void voicePacketRoundTripKeepsHeaderReadableBodyEncrypted() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] id = ChannelCrypto.newBurstId();
        byte[] plain = packet(id, 300, 0, 90);
        byte[] wire = VoiceWire.seal(c, plain);
        assertEquals(plain.length + 16, wire.length);
        assertArrayEquals(Arrays.copyOf(plain, 11), Arrays.copyOf(wire, 11));
        assertFalse(Arrays.equals(Arrays.copyOfRange(plain, 11, 40), Arrays.copyOfRange(wire, 11, 40)));
        assertArrayEquals(plain, VoiceWire.open(c, wire));
    }

    @Test public void alteringAnyHeaderFieldOrBodyByteFails() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] wire = VoiceWire.seal(c, packet(ChannelCrypto.newBurstId(), 5, 0x01, 1));
        for (int i = 0; i < wire.length; i++) {
            byte[] t = wire.clone(); t[i] ^= 0x01;
            assertNull("flip byte " + i, VoiceWire.open(c, t));
        }
    }

    @Test public void startCannotBeTurnedIntoEnd() {
        ChannelCrypto c = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] wire = VoiceWire.seal(c, packet(ChannelCrypto.newBurstId(), 0, 0x01, 1));
        wire[10] = 0x02;
        assertNull(VoiceWire.open(c, wire));
    }

    @Test public void otherChannelAndJunkRejected() {
        ChannelCrypto a = new ChannelCrypto(ChannelCrypto.generateKey()), b = new ChannelCrypto(ChannelCrypto.generateKey());
        byte[] wire = VoiceWire.seal(a, packet(ChannelCrypto.newBurstId(), 1, 0, 20));
        assertNull(VoiceWire.open(b, wire));
        assertNull(VoiceWire.open(a, null));
        assertNull(VoiceWire.open(a, new byte[5]));
        java.util.Random r = new java.util.Random(3);
        for (int i = 0; i < 2000; i++) { byte[] g = new byte[r.nextInt(100)]; r.nextBytes(g); assertNull(VoiceWire.open(a, g)); }
    }

    @Test public void textRoundTripAndLimits() {
        AtomicLong now = new AtomicLong(1_000_000);
        byte[] key = ChannelCrypto.generateKey();
        SecureText alice = new SecureText(new ChannelCrypto(key), now::get), bob = new SecureText(new ChannelCrypto(key), now::get);
        SecureText.Received r = bob.open(alice.seal("héllo ☂ wörld"));
        assertNotNull(r);
        assertEquals("héllo ☂ wörld", r.text);
        try { alice.seal(""); fail(); } catch (IllegalArgumentException expected) { }
        try { alice.seal(new String(new char[SecureText.MAX_BYTES + 1]).replace('\0', 'x')); fail(); } catch (IllegalArgumentException expected) { }
        assertNotNull(bob.open(alice.seal(new String(new char[SecureText.MAX_BYTES]).replace('\0', 'x'))));
    }

    @Test public void capturedMessageCannotBeReplayedAfterRead() {
        AtomicLong now = new AtomicLong(1_000_000);
        byte[] key = ChannelCrypto.generateKey();
        SecureText alice = new SecureText(new ChannelCrypto(key), now::get), bob = new SecureText(new ChannelCrypto(key), now::get);
        byte[] sealed = alice.seal("meet at 5");
        assertNotNull(bob.open(sealed));
        assertNull(bob.open(sealed));
    }

    @Test public void staleAndFutureMessagesRejected() {
        AtomicLong now = new AtomicLong(10_000_000);
        byte[] key = ChannelCrypto.generateKey();
        SecureText alice = new SecureText(new ChannelCrypto(key), now::get), bob = new SecureText(new ChannelCrypto(key), now::get);
        byte[] sealed = alice.seal("old");
        now.addAndGet(SecureText.LIFETIME_MS - 1);
        SecureText bob2 = new SecureText(new ChannelCrypto(key), now::get);
        assertNotNull(bob2.open(sealed));
        byte[] sealed2 = alice.seal("older");
        now.addAndGet(SecureText.LIFETIME_MS);
        assertNull(bob.open(sealed2));
        // sender clock far ahead
        AtomicLong ahead = new AtomicLong(now.get() + SecureText.LIFETIME_MS + 1);
        SecureText fast = new SecureText(new ChannelCrypto(key), ahead::get);
        assertNull(bob.open(fast.seal("from the future")));
    }

    @Test public void wrongKeyAndTamperRejected() {
        AtomicLong now = new AtomicLong(5);
        SecureText a = new SecureText(new ChannelCrypto(ChannelCrypto.generateKey()), now::get);
        SecureText b = new SecureText(new ChannelCrypto(ChannelCrypto.generateKey()), now::get);
        byte[] s = a.seal("x");
        assertNull(b.open(s));
        s[s.length - 1] ^= 1;
        assertNull(a.open(s));
    }
}
