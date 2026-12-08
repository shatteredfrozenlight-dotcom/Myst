package myst.mesh;

import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import myst.core.*;
import org.junit.Test;

public class TransportFallbackTest {
    static final class Fake implements Transport, TransportSupervisor.Tier {
        final String name; final int kbps; boolean up; final Set<String> peers = new LinkedHashSet<>();
        final List<byte[]> sent = new ArrayList<>(); int starts, stops; Receiver rx;
        Fake(String name, int kbps) { this.name = name; this.kbps = kbps; }
        public TransportCaps caps() { return new TransportCaps(name, TransportCaps.Delivery.DATAGRAM, 4096, kbps, kbps < 24); }
        public boolean isUp() { return up; }
        public Set<String> peers() { return up ? new LinkedHashSet<>(peers) : Collections.emptySet(); }
        public boolean send(byte[] f, String to) { sent.add(f); return true; }
        public void setReceiver(Receiver r) { rx = r; }
        public Transport transport() { return this; }
        public void start() { up = true; starts++; }
        public void stop() { up = false; stops++; }
        public String label() { return name; }
    }

    private final AtomicLong clock = new AtomicLong(0);
    private final Fake lan = new Fake("LAN", 5000), direct = new Fake("Wi-Fi Direct", 2000), ble = new Fake("Bluetooth", 8);

    private TransportSupervisor sup() {
        return new TransportSupervisor(Arrays.asList(lan, direct, ble),
            Arrays.asList(new TransportSupervisor.Config(0, 0, true), new TransportSupervisor.Config(5_000, 60_000, false), new TransportSupervisor.Config(5_000, 60_000, false)),
            clock::get);
    }

    private void run(TransportSupervisor s, long ms) { for (long t = 0; t < ms; t += 500) { clock.addAndGet(500); s.tick(); } }

    @Test public void startsWithLanOnlyAndFallsBackInOrderWhenNobodyIsFound() {
        TransportSupervisor s = sup();
        s.tick();
        assertEquals(Arrays.asList("LAN"), s.active());
        run(s, 4_000);
        assertEquals("not yet", Arrays.asList("LAN"), s.active());
        run(s, 2_000);
        assertEquals(Arrays.asList("LAN", "Wi-Fi Direct"), s.active());
        run(s, 3_500);
        assertEquals("Direct was lonely too, but needs its own grace", Arrays.asList("LAN", "Wi-Fi Direct"), s.active());
        run(s, 1_500);
        assertEquals(Arrays.asList("LAN", "Wi-Fi Direct", "Bluetooth"), s.active());
    }

    @Test public void staysOnLanWhenSomeoneIsThere() {
        TransportSupervisor s = sup();
        lan.peers.add("p1");
        s.tick(); run(s, 30_000);
        assertEquals(Arrays.asList("LAN"), s.active());
        assertEquals(0, direct.starts); assertEquals(0, ble.starts);
    }

    @Test public void aPeerAppearingOnLanStopsTheFallbackFromGoingFurther() {
        TransportSupervisor s = sup();
        s.tick(); run(s, 6_000);
        assertEquals(Arrays.asList("LAN", "Wi-Fi Direct"), s.active());
        lan.peers.add("p1");
        run(s, 30_000);
        assertEquals("bluetooth never started", 0, ble.starts);
    }

    @Test public void fallbackRadiosTurnOffAgainOnceLanWorksAndTheyAreIdle() {
        TransportSupervisor s = sup();
        s.tick(); run(s, 12_000);
        assertEquals(3, s.active().size());
        lan.peers.add("p1");
        run(s, 50_000);
        assertEquals("still on: LAN has not been stable for a minute", 3, s.active().size());
        run(s, 20_000);
        assertEquals(Arrays.asList("LAN"), s.active());
        assertEquals(1, direct.stops); assertEquals(1, ble.stops);
    }

    @Test public void aFallbackRadioThatHasPeersIsNeverSwitchedOff() {
        TransportSupervisor s = sup();
        s.tick(); run(s, 12_000);
        ble.peers.add("far-away");
        lan.peers.add("p1");
        run(s, 300_000);
        assertTrue(s.active().contains("Bluetooth"));
        assertEquals(0, ble.stops);
    }

    @Test public void alwaysOnTierStartsImmediately() {
        TransportSupervisor s = new TransportSupervisor(Arrays.asList(lan, direct, ble),
            Arrays.asList(new TransportSupervisor.Config(0, 0, true), new TransportSupervisor.Config(5_000, 60_000, false), new TransportSupervisor.Config(0, 0, true)), clock::get);
        s.tick();
        assertEquals(Arrays.asList("LAN", "Bluetooth"), s.active());
        run(s, 600_000);
        assertEquals(0, ble.stops);
    }

    @Test public void stopAllTurnsEverythingOff() {
        TransportSupervisor s = sup();
        s.tick(); run(s, 12_000);
        s.stopAll();
        assertTrue(s.active().isEmpty());
        assertFalse(lan.up || direct.up || ble.up);
    }

    // ---- router: voice avoids slow links while a fast link has neighbours ----

    private MeshRouter router() {
        return new MeshRouter(Arrays.<Transport>asList(lan, direct, ble), clock::get, (d, r) -> r.run(), new Random(1), (t, p, f) -> { });
    }

    @Test public void voiceSkipsBluetoothWhenLanHasNeighboursButChatUsesBoth() {
        lan.up = true; ble.up = true; lan.peers.add("a"); ble.peers.add("b");
        MeshRouter r = router();
        r.originate(MeshRouter.TYPE_VOICE, new byte[40]);
        assertEquals(1, lan.sent.size()); assertEquals(0, ble.sent.size());
        r.originate(MeshRouter.TYPE_CHAT, new byte[40]);
        assertEquals(2, lan.sent.size()); assertEquals(1, ble.sent.size());
    }

    @Test public void voiceFallsBackToBluetoothWhenNoFastLinkHasAnyone() {
        lan.up = true; ble.up = true; ble.peers.add("b");
        MeshRouter r = router();
        r.originate(MeshRouter.TYPE_VOICE, new byte[40]);
        assertEquals(1, ble.sent.size());
    }

    @Test public void aFrameFromBluetoothIsBridgedOntoLan() {
        lan.up = true; ble.up = true; lan.peers.add("a"); ble.peers.add("b");
        MeshRouter r = router();
        byte[] f = new byte[10 + 5]; f[0] = MeshRouter.TYPE_CHAT; f[1] = 3; f[2] = 9;
        ble.rx.onFrame("b", f);
        assertEquals("relayed to the LAN neighbour", 1, lan.sent.size());
        assertEquals("not echoed back to its sender", 0, ble.sent.size());
    }
}
