package myst.core;

import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class CoreTest {
    // ---- EphemeralMessageStore ----
    @Test public void readMessageIsDeletedThirtySecondsLater() {
        AtomicLong c = new AtomicLong(1000); EphemeralMessageStore s = new EphemeralMessageStore(c::get);
        s.add("1", "a", "hi");
        assertEquals(-1, s.msUntilDeleted("1"));
        c.addAndGet(5000); s.markRead("1");
        assertEquals(1, s.size());
        assertEquals(30_000, s.msUntilDeleted("1"));
        c.addAndGet(29_999); assertEquals(1, s.size());
        c.addAndGet(1); assertEquals(0, s.size());
    }

    @Test public void markingReadAgainDoesNotExtendTheCountdown() {
        AtomicLong c = new AtomicLong(); EphemeralMessageStore s = new EphemeralMessageStore(c::get);
        s.add("1", "a", "hi"); s.markRead("1");
        c.addAndGet(20_000); s.markRead("1");
        c.addAndGet(10_000); assertEquals(0, s.size());
    }

    @Test public void unreadMessageStillDiesAtFifteenMinutesAndReadOneNeverOutlivesIt() {
        AtomicLong c = new AtomicLong(); EphemeralMessageStore s = new EphemeralMessageStore(c::get);
        s.add("1", "a", "hi");
        c.set(EphemeralMessageStore.MAX_LIFETIME_MS - 10_000); s.markRead("1");
        c.set(EphemeralMessageStore.MAX_LIFETIME_MS); assertEquals(0, s.size());
    }

    @Test public void markAllReadStartsCountdownForEach() {
        AtomicLong c = new AtomicLong(); EphemeralMessageStore s = new EphemeralMessageStore(c::get);
        s.add("1", "a", "x"); s.add("2", "a", "y"); s.markAllRead();
        assertEquals(2, s.size()); c.set(30_000); assertEquals(0, s.size());
    }

    @Test public void messageExpiresAtFifteenMinutes() {
        AtomicLong c = new AtomicLong(); EphemeralMessageStore s = new EphemeralMessageStore(c::get);
        s.add("1", "a", "hi");
        c.set(EphemeralMessageStore.MAX_LIFETIME_MS - 1); assertEquals(1, s.size());
        c.set(EphemeralMessageStore.MAX_LIFETIME_MS); assertEquals(0, s.size());
    }

    @Test public void duplicateIdsIgnoredAndWipeClears() {
        EphemeralMessageStore s = new EphemeralMessageStore(new AtomicLong()::get);
        s.add("1", "a", "hi"); s.add("1", "a", "again");
        assertEquals(1, s.size());
        assertEquals("hi", s.snapshot().get(0).text);
        s.add("2", "b", "y"); s.wipe();
        assertEquals(0, s.size());
    }

    // ---- VoicePacket ----
    private final byte[] id = {0, 1, 2, 3, 4, 5, 6, 7};

    @Test public void startDataEndRoundTrip() {
        VoicePacket p = VoicePacket.decode(VoicePacket.encode(new VoicePacket.Start(id, 0, VoicePacket.Codec.AAC_LC_16K_MONO)));
        assertTrue(p instanceof VoicePacket.Start);
        assertEquals(VoicePacket.Codec.AAC_LC_16K_MONO, ((VoicePacket.Start) p).codec);
        List<byte[]> frames = Arrays.asList(new byte[] {1, 2, 3}, new byte[] {9}, new byte[300]);
        VoicePacket d = VoicePacket.decode(VoicePacket.encode(new VoicePacket.Data(id, 513, frames)));
        assertTrue(d instanceof VoicePacket.Data);
        assertEquals(513, d.seq);
        assertEquals(3, ((VoicePacket.Data) d).frames.size());
        assertArrayEquals(new byte[300], ((VoicePacket.Data) d).frames.get(2));
        VoicePacket e = VoicePacket.decode(VoicePacket.encode(new VoicePacket.End(id, 7, 42)));
        assertEquals(42, ((VoicePacket.End) e).totalPackets);
    }

    @Test public void malformedVoicePacketsReturnNullNeverThrow() {
        assertNull(VoicePacket.decode(null));
        assertNull(VoicePacket.decode(new byte[0]));
        assertNull(VoicePacket.decode(new byte[10]));
        byte[] bad = VoicePacket.encode(new VoicePacket.Data(id, 1, Collections.singletonList(new byte[] {1, 2, 3})));
        assertNull(VoicePacket.decode(Arrays.copyOf(bad, bad.length - 1)));
        byte[] both = VoicePacket.encode(new VoicePacket.End(id, 1, 1)); both[10] = 0x03;
        assertNull(VoicePacket.decode(both));
        Random rnd = new Random(1);
        for (int i = 0; i < 5000; i++) { byte[] g = new byte[rnd.nextInt(40)]; rnd.nextBytes(g); VoicePacket.decode(g); }
    }

    @Test public void seqOutOfRangeRejectedOnEncode() {
        try { VoicePacket.encode(new VoicePacket.End(id, 65536, 1)); fail(); } catch (IllegalArgumentException expected) { }
    }

    // ---- FloorControl ----
    @Test public void firstSpeakerWinsAndBlocksTransmit() {
        FloorControl f = new FloorControl(new AtomicLong()::get);
        assertTrue(f.onPacketHeard("alice"));
        assertFalse(f.onPacketHeard("bob"));
        assertFalse(f.requestTransmit());
        assertEquals(FloorControl.Kind.RECEIVING, f.state().kind);
        assertEquals("alice", f.state().speaker);
    }

    @Test public void silentSpeakerTimesOut() {
        AtomicLong c = new AtomicLong(); FloorControl f = new FloorControl(c::get);
        f.onPacketHeard("alice");
        c.set(FloorControl.STALE_MS + 1);
        assertEquals(FloorControl.Kind.IDLE, f.state().kind);
        assertTrue(f.requestTransmit());
        assertEquals(FloorControl.Kind.TRANSMITTING, f.state().kind);
        f.releaseTransmit();
        assertEquals(FloorControl.Kind.IDLE, f.state().kind);
    }

    @Test public void endOfBurstFreesFloor() {
        FloorControl f = new FloorControl(new AtomicLong()::get);
        f.onPacketHeard("alice"); f.onBurstEnded("alice");
        assertTrue(f.requestTransmit());
    }

    // ---- TransportPolicy ----
    static final class T implements Transport {
        final TransportCaps caps; final boolean up;
        T(String id, TransportCaps.Delivery d, int kbps, boolean low, boolean up) { caps = new TransportCaps(id, d, 512, kbps, low); this.up = up; }
        public TransportCaps caps() { return caps; }
        public boolean isUp() { return up; }
        public Set<String> peers() { return Collections.emptySet(); }
        public boolean send(byte[] f, String to) { return true; }
        public void setReceiver(Receiver r) { }
    }
    private final T ble = new T("ble", TransportCaps.Delivery.RELIABLE, 8, true, true);
    private final T aware = new T("wifi-aware", TransportCaps.Delivery.DATAGRAM, 2000, false, true);

    @Test public void chatPrefersBleVoicePrefersWifi() {
        assertEquals("ble", TransportPolicy.order(TransportPolicy.Purpose.CHAT, Arrays.<Transport>asList(aware, ble)).get(0).caps().id);
        assertEquals("wifi-aware", TransportPolicy.order(TransportPolicy.Purpose.VOICE, Arrays.<Transport>asList(ble, aware)).get(0).caps().id);
    }

    @Test public void downTransportsSkippedAndBleDegradedForVoice() {
        T down = new T("x", TransportCaps.Delivery.DATAGRAM, 9999, false, false);
        List<Transport> o = TransportPolicy.order(TransportPolicy.Purpose.VOICE, Arrays.<Transport>asList(down, ble));
        assertEquals(1, o.size());
        assertTrue(TransportPolicy.isDegradedForVoice(ble));
        assertFalse(TransportPolicy.isDegradedForVoice(aware));
    }
}
