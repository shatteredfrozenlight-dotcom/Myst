package myst.mesh;

import static org.junit.Assert.*;

import java.util.*;
import myst.core.FloorControl;
import myst.core.VoicePacket;
import myst.crypto.ChannelCrypto;
import myst.voice.VoiceReceiver;
import myst.voice.VoiceSender;
import org.junit.Test;

/** Full path over the simulated mesh: sender -> encrypt -> router -> relays -> router -> decrypt -> jitter -> player. */
public class VoiceE2ETest {
    static final class Station {
        final SimNet.Node node; final ChannelCrypto crypto; final FloorControl floor; final VoiceReceiver rx; final VoiceSender tx;
        final List<byte[]> played = new ArrayList<>();
        int starts, ends, lost;

        Station(SimNet net, SimNet.Node node, byte[] key) {
            this.node = node; this.crypto = new ChannelCrypto(key);
            this.floor = new FloorControl(() -> net.now);
            this.rx = new VoiceReceiver(crypto, floor, () -> net.now, new VoiceReceiver.Listener() {
                public void onBurstStart(String id) { starts++; }
                public void onFrames(String id, VoicePacket.Codec c, List<byte[]> frames) { played.addAll(frames); }
                public void onBurstEnd(String id, int lostPackets) { ends++; lost += lostPackets; }
            }, 3, 200, 250);
            this.tx = new VoiceSender(crypto, wire -> node.router.originate(MeshRouter.TYPE_VOICE, wire), VoicePacket.Codec.OPUS_16K_MONO, 2, 10);
        }
    }

    /** Builds stations on a line; node routers deliver voice payloads to their receiver. */
    static List<Station> lineOfStations(SimNet net, int n, byte[] key) {
        List<SimNet.Node> nodes = new ArrayList<>();
        for (int i = 0; i < n; i++) nodes.add(net.addNode("s" + i));
        for (int i = 0; i + 1 < n; i++) net.link(nodes.get(i), nodes.get(i + 1));
        final List<Station> st = new ArrayList<>();
        for (SimNet.Node node : nodes) {
            final Station[] holder = new Station[1];
            node.router = new MeshRouter(Collections.<myst.core.Transport>singletonList(node), () -> net.now, net::schedule,
                new Random(node.name.hashCode() + net.seed),
                (type, payload, from) -> { if (type == MeshRouter.TYPE_VOICE && holder[0] != null) holder[0].rx.onWire(payload); });
            holder[0] = new Station(net, node, key);
            st.add(holder[0]);
        }
        // receivers are polled every 20 ms of virtual time
        for (final Station s : st) tickLoop(net, s);
        return st;
    }

    static void tickLoop(SimNet net, Station s) { net.schedule(20, () -> { s.rx.tick(); tickLoop(net, s); }); }

    /** Speaker talks for `frames` 20 ms frames; frame i contains i (2 bytes) + filler. */
    static void talk(SimNet net, Station s, int frames) {
        assertTrue("floor", s.floor.requestTransmit());
        s.tx.start();
        s.rx.ignoreBurst(s.tx.burstId());
        for (int i = 0; i < frames; i++) {
            final int k = i;
            net.schedule(20L * (i + 1), () -> s.tx.pushFrame(new byte[] {(byte) (k >> 8), (byte) k, 7, 7, 7, 7, 7, 7}));
        }
        net.schedule(20L * (frames + 1), () -> { s.tx.stop(); s.floor.releaseTransmit(); });
    }

    private static int idx(byte[] f) { return ((f[0] & 0xFF) << 8) | (f[1] & 0xFF); }

    @Test public void listenersWithinRangeHearEveryFrameInOrderExactly() {
        SimNet net = new SimNet(21);
        List<Station> st = lineOfStations(net, 5, ChannelCrypto.generateKey());
        talk(net, st.get(0), 100);
        net.runFor(4000);
        for (int i = 1; i <= 3; i++) {  // voice ttl 3
            Station s = st.get(i);
            assertEquals("station " + i, 100, s.played.size());
            for (int k = 0; k < 100; k++) assertEquals(k, idx(s.played.get(k)));
            assertEquals(1, s.starts); assertEquals(1, s.ends); assertEquals(0, s.lost);
        }
        assertEquals("beyond ttl hears nothing", 0, st.get(4).played.size());
        assertEquals("speaker does not play own audio", 0, st.get(0).played.size());
    }

    @Test public void stationWithWrongKeyRelaysButCannotListen() {
        SimNet net = new SimNet(22);
        List<Station> st = lineOfStations(net, 4, ChannelCrypto.generateKey());
        // replace station 1's crypto with a different key (an outsider that still relays packets)
        SimNet.Node mid = st.get(1).node;
        final Station outsider = new Station(net, mid, ChannelCrypto.generateKey());
        mid.router = new MeshRouter(Collections.<myst.core.Transport>singletonList(mid), () -> net.now, net::schedule, new Random(5),
            (type, payload, from) -> outsider.rx.onWire(payload));
        tickLoop(net, outsider);
        talk(net, st.get(0), 50);
        net.runFor(3000);
        assertEquals(0, outsider.played.size());
        assertTrue(outsider.rx.rejectedForged > 0);
        assertEquals("traffic still crosses the outsider", 50, st.get(2).played.size());
    }

    @Test public void forgedAndReplayedPacketsAddNoAudio() {
        SimNet net = new SimNet(23);
        List<Station> st = lineOfStations(net, 3, ChannelCrypto.generateKey());
        final List<byte[]> captured = new ArrayList<>();
        SimNet.Node eve = st.get(1).node;
        final MeshRouter.Listener orig = null;
        talk(net, st.get(0), 30);
        net.runFor(1500);
        int heard = st.get(2).played.size();
        assertEquals(30, heard);
        // attacker injects random junk shaped like voice packets
        Random r = new Random(1);
        for (int i = 0; i < 200; i++) { byte[] g = new byte[40 + r.nextInt(60)]; r.nextBytes(g); st.get(2).rx.onWire(g); }
        // and a bit-flipped copy of a real packet
        final byte[][] real = new byte[1][];
        ChannelCrypto key = st.get(0).crypto;
        VoiceSenderCapture.capture(key, real);
        real[0][real[0].length - 1] ^= 1;
        st.get(2).rx.onWire(real[0]);
        net.runFor(500);
        assertEquals(heard, st.get(2).played.size());
        assertTrue(st.get(2).rx.rejectedForged >= 201);
    }

    /** Helper: produce one valid sealed packet for the given key. */
    static final class VoiceSenderCapture {
        static void capture(ChannelCrypto key, byte[][] out) {
            VoiceSender s = new VoiceSender(key, w -> { if (out[0] == null) out[0] = w; }, VoicePacket.Codec.OPUS_16K_MONO, 1, 10);
            s.start();
        }
    }

    @Test public void secondSpeakerIsBlockedWhileFloorIsBusyThenAllowedAfter() {
        SimNet net = new SimNet(24);
        List<Station> st = lineOfStations(net, 3, ChannelCrypto.generateKey());
        talk(net, st.get(0), 50);          // talks for ~1 s
        net.runFor(400);
        assertEquals(FloorControl.Kind.RECEIVING, st.get(2).floor.state().kind);
        assertFalse("floor busy", st.get(2).floor.requestTransmit());
        net.runFor(2000);                  // burst ended
        assertEquals(FloorControl.Kind.IDLE, st.get(2).floor.state().kind);
        assertTrue(st.get(2).floor.requestTransmit());
        st.get(2).floor.releaseTransmit();
    }

    @Test public void tenPercentLossDegradesGracefullyAndNeverStalls() {
        SimNet net = new SimNet(25);
        net.loss = 0.10;
        List<Station> st = lineOfStations(net, 3, ChannelCrypto.generateKey());
        talk(net, st.get(0), 200);        // 4 s of audio
        net.runFor(8000);
        Station s = st.get(2);
        assertEquals("burst closed", 1, s.ends);
        assertTrue("heard " + s.played.size(), s.played.size() >= 120);  // most audio survives 2 lossy hops
        assertTrue(s.played.size() <= 200);
        int prev = -1;
        for (byte[] fr : s.played) { assertTrue("order", idx(fr) > prev); prev = idx(fr); }
    }

    @Test public void lateJoinerWaitsForStartRepeatThenPlays() {
        SimNet net = new SimNet(26);
        List<Station> st = lineOfStations(net, 2, ChannelCrypto.generateKey());
        // the listener's radio is off for the first second (misses START)
        st.get(1).node.up = false;
        talk(net, st.get(0), 150);        // 3 s, START repeats every 10 data packets (20 frames = 0.4 s)
        net.runFor(1000);
        st.get(1).node.up = true;
        net.runFor(4000);
        Station l = st.get(1);
        assertTrue("heard " + l.played.size(), l.played.size() > 40 && l.played.size() < 150);
        assertEquals(1, l.starts);
    }

    @Test public void wipeStopsEverything() {
        SimNet net = new SimNet(27);
        List<Station> st = lineOfStations(net, 2, ChannelCrypto.generateKey());
        talk(net, st.get(0), 20);
        net.runFor(200);
        st.get(1).rx.wipe();
        int before = st.get(1).played.size();
        net.runFor(2000);
        assertTrue(st.get(1).played.size() <= before + 24); // remaining packets start a fresh burst at most
    }
}
