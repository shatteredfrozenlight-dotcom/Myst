package myst.crypto;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public class NoiseHandshakeTest {
    static final byte[] PRO = "myst/1".getBytes(StandardCharsets.US_ASCII);

    /** Runs the full 3-message handshake. Returns {initiatorTransport, responderTransport}. */
    static NoiseTransport[] connect(MystIdentity a, MystIdentity b) throws Exception {
        NoiseHandshake i = NoiseHandshake.initiator(a, PRO), r = NoiseHandshake.responder(b, PRO);
        byte[] m1 = i.write(null);
        r.read(m1);
        byte[] m2 = r.write("hello-from-responder".getBytes());
        assertArrayEquals("hello-from-responder".getBytes(), i.read(m2));
        byte[] m3 = i.write("hello-from-initiator".getBytes());
        assertArrayEquals("hello-from-initiator".getBytes(), r.read(m3));
        assertTrue(i.isComplete());
        assertTrue(r.isComplete());
        return new NoiseTransport[] { i.finish(), r.finish() };
    }

    @Test public void handshakeAuthenticatesBothIdentities() throws Exception {
        MystIdentity a = MystIdentity.generate(), b = MystIdentity.generate();
        NoiseTransport[] t = connect(a, b);
        assertEquals(a.fingerprint(), t[1].remoteFingerprint());
        assertEquals(b.fingerprint(), t[0].remoteFingerprint());
        assertArrayEquals(t[0].handshakeHash(), t[1].handshakeHash());
    }

    @Test public void messagesRoundTripBothDirections() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        byte[] ad = "chat".getBytes();
        assertArrayEquals("hi".getBytes(), t[1].decrypt(t[0].encrypt("hi".getBytes(), ad), ad));
        assertArrayEquals("yo".getBytes(), t[0].decrypt(t[1].encrypt("yo".getBytes(), ad), ad));
    }

    @Test public void ciphertextDoesNotContainPlaintext() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        byte[] pt = "attack at dawn attack at dawn".getBytes();
        String ct = new String(t[0].encrypt(pt, null), StandardCharsets.ISO_8859_1);
        assertFalse(ct.contains("attack"));
    }

    @Test public void tamperedPacketIsRejected() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        for (int pos = 0; pos < 8 + 5 + 16; pos++) {
            byte[] p = t[0].encrypt("hello".getBytes(), null);
            p[pos] ^= 0x01;
            assertNull("flip at " + pos, t[1].decrypt(p, null));
        }
        // a good packet still works after failed attempts (failures don't poison the window)
        assertNotNull(t[1].decrypt(t[0].encrypt("ok".getBytes(), null), null));
    }

    @Test public void wrongAssociatedDataIsRejected() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        assertNull(t[1].decrypt(t[0].encrypt("x".getBytes(), "A".getBytes()), "B".getBytes()));
    }

    @Test public void replayIsRejected() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        byte[] p = t[0].encrypt("once".getBytes(), null);
        assertNotNull(t[1].decrypt(p, null));
        assertNull(t[1].decrypt(p, null));
    }

    @Test public void reorderedPacketsAreAcceptedWithinWindow() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        byte[][] ps = new byte[10][];
        for (int i = 0; i < 10; i++) ps[i] = t[0].encrypt(("m" + i).getBytes(), null);
        int[] order = {3, 0, 9, 1, 8, 2, 7, 4, 6, 5};
        for (int i : order) assertArrayEquals(("m" + i).getBytes(), t[1].decrypt(ps[i], null));
        for (int i : order) assertNull("replay " + i, t[1].decrypt(ps[i], null));
    }

    @Test public void packetsOlderThanWindowAreRejected() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        byte[] old = t[0].encrypt("old".getBytes(), null);
        for (int i = 0; i < 70; i++) assertNotNull(t[1].decrypt(t[0].encrypt(new byte[] {1}, null), null));
        assertNull(t[1].decrypt(old, null));
    }

    @Test public void packetFromDifferentSessionIsRejected() throws Exception {
        NoiseTransport[] s1 = connect(MystIdentity.generate(), MystIdentity.generate());
        NoiseTransport[] s2 = connect(MystIdentity.generate(), MystIdentity.generate());
        assertNull(s2[1].decrypt(s1[0].encrypt("x".getBytes(), null), null));
    }

    @Test public void garbageNeverThrows() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 3000; i++) { byte[] g = new byte[rnd.nextInt(80)]; rnd.nextBytes(g); assertNull(t[1].decrypt(g, null)); }
        assertNull(t[1].decrypt(null, null));
    }

    @Test public void tamperedHandshakeFails() throws Exception {
        MystIdentity a = MystIdentity.generate(), b = MystIdentity.generate();
        NoiseHandshake i = NoiseHandshake.initiator(a, PRO), r = NoiseHandshake.responder(b, PRO);
        r.read(i.write(null));
        byte[] m2 = r.write(null);
        m2[40] ^= 1; // man in the middle flips a bit inside the encrypted static key
        try { i.read(m2); fail("handshake should fail"); } catch (java.security.GeneralSecurityException expected) { }
    }

    @Test public void prologueMismatchFails() throws Exception {
        NoiseHandshake i = NoiseHandshake.initiator(MystIdentity.generate(), "myst/1".getBytes());
        NoiseHandshake r = NoiseHandshake.responder(MystIdentity.generate(), "myst/2".getBytes());
        byte[] m1 = i.write(null);
        r.read(m1);
        byte[] m2 = r.write(null);
        try { i.read(m2); fail("should fail"); } catch (java.security.GeneralSecurityException expected) { }
    }

    @Test public void identityRestoresFromPrivateKey() throws Exception {
        MystIdentity a = MystIdentity.generate();
        MystIdentity again = MystIdentity.fromPrivate(a.exportPrivate());
        assertEquals(a.fingerprint(), again.fingerprint());
        NoiseTransport[] t = connect(again, MystIdentity.generate());
        assertEquals(a.fingerprint(), t[1].remoteFingerprint());
    }

    @Test public void destroyedSessionStopsWorking() throws Exception {
        NoiseTransport[] t = connect(MystIdentity.generate(), MystIdentity.generate());
        byte[] p = t[0].encrypt("x".getBytes(), null);
        t[1].destroy();
        assertNull(t[1].decrypt(p, null));
    }
}
