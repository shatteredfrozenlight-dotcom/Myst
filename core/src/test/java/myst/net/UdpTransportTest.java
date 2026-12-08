package myst.net;

import static org.junit.Assert.*;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import myst.core.FloorControl;
import myst.core.Transport;
import myst.core.VoicePacket;
import myst.crypto.ChannelCrypto;
import myst.crypto.SecureText;
import myst.mesh.MeshRouter;
import myst.voice.VoiceReceiver;
import myst.voice.VoiceSender;
import org.junit.After;
import org.junit.Test;

/** Real UDP sockets over loopback. */
public class UdpTransportTest {
    private static final InetAddress LO = InetAddress.getLoopbackAddress();
    private final List<UdpTransport> open = new ArrayList<>();
    private final List<ScheduledExecutorService> execs = new ArrayList<>();

    @After public void cleanup() { for (UdpTransport t : open) t.close(); for (ScheduledExecutorService e : execs) e.shutdownNow(); }

    private ScheduledExecutorService exec() { ScheduledExecutorService e = Executors.newSingleThreadScheduledExecutor(); execs.add(e); return e; }

    private UdpTransport node(ScheduledExecutorService ex) throws Exception {
        UdpTransport t = new UdpTransport(LO, 0, Collections.<InetSocketAddress>emptyList(), 50, 600, ex, true);
        open.add(t);
        return t;
    }

    private static void link(UdpTransport a, UdpTransport b) {
        a.addDiscoveryTarget(new InetSocketAddress(LO, b.localPort()));
        b.addDiscoveryTarget(new InetSocketAddress(LO, a.localPort()));
    }

    static boolean await(BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) { if (c.getAsBoolean()) return true; Thread.sleep(10); }
        return c.getAsBoolean();
    }

    @Test public void peersDiscoverEachOtherViaBeacons() throws Exception {
        UdpTransport a = node(exec()), b = node(exec());
        link(a, b);
        assertTrue(await(() -> a.peers().contains(b.selfId()) && b.peers().contains(a.selfId()), 3000));
        assertFalse("never lists itself", a.peers().contains(a.selfId()));
    }

    @Test public void unicastAndBroadcastDeliverBytesExactly() throws Exception {
        UdpTransport a = node(exec()), b = node(exec()), c = node(exec());
        link(a, b); link(a, c);
        final List<byte[]> gotB = new CopyOnWriteArrayList<>(), gotC = new CopyOnWriteArrayList<>();
        b.setReceiver((from, f) -> gotB.add(f)); c.setReceiver((from, f) -> gotC.add(f));
        assertTrue(await(() -> a.peers().size() == 2, 3000));
        byte[] frame = new byte[1000]; new Random(1).nextBytes(frame);
        assertTrue(a.send(frame, b.selfId()));
        assertTrue(await(() -> gotB.size() == 1, 2000));
        assertArrayEquals(frame, gotB.get(0));
        assertEquals(0, gotC.size());
        assertTrue(a.send(frame, null));
        assertTrue(await(() -> gotB.size() == 2 && gotC.size() == 1, 2000));
    }

    @Test public void oversizeEmptyAndUnknownPeerSendsAreRejected() throws Exception {
        UdpTransport a = node(exec());
        assertFalse(a.send(new byte[UdpTransport.MAX_FRAME + 1], null));
        assertFalse(a.send(new byte[0], null));
        assertFalse(a.send(new byte[10], "deadbeefdeadbeef"));
        assertFalse("no peers yet", a.send(new byte[10], null));
    }

    @Test public void garbageAndForeignDatagramsAreIgnored() throws Exception {
        UdpTransport a = node(exec());
        final AtomicInteger calls = new AtomicInteger();
        a.setReceiver((from, f) -> calls.incrementAndGet());
        try (DatagramSocket evil = new DatagramSocket()) {
            Random r = new Random(5);
            for (int i = 0; i < 300; i++) { byte[] g = new byte[r.nextInt(80)]; r.nextBytes(g); evil.send(new DatagramPacket(g, g.length, LO, a.localPort())); }
            byte[] almost = {'M', 'Y', 2, 1, 1, 2, 3, 4, 5, 6, 7, 8, 9};      // wrong version
            evil.send(new DatagramPacket(almost, almost.length, LO, a.localPort()));
            byte[] dataNoPayload = {'M', 'Y', 1, 1, 1, 2, 3, 4, 5, 6, 7, 8};  // DATA with empty payload
            evil.send(new DatagramPacket(dataNoPayload, dataNoPayload.length, LO, a.localPort()));
            byte[] helloWithJunk = {'M', 'Y', 1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
            evil.send(new DatagramPacket(helloWithJunk, helloWithJunk.length, LO, a.localPort()));
        }
        Thread.sleep(300);
        assertEquals(0, calls.get());
        assertTrue(a.peers().isEmpty());
        assertTrue(a.ignoredDatagrams > 250);
        assertTrue("still alive", a.isUp());
    }

    @Test public void silentPeersExpire() throws Exception {
        UdpTransport a = node(exec()), b = node(exec());
        link(a, b);
        assertTrue(await(() -> a.peers().contains(b.selfId()), 3000));
        b.close();
        assertTrue(await(() -> a.peers().isEmpty(), 3000));
    }

    @Test public void lanOnlyGuardClassifiesAddresses() throws Exception {
        String[] local = {"10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.43.1", "169.254.7.7", "255.255.255.255", "239.255.77.1", "fe80::1", "fd12:3456::1", "ff02::1"};
        String[] remote = {"8.8.8.8", "1.1.1.1", "172.15.0.1", "172.32.0.1", "100.64.1.1", "93.184.216.34", "0.0.0.0", "224.0.0.251", "2606:4700::1111", "::"};
        for (String s : local) assertTrue(s, UdpTransport.isLocalNetwork(InetAddress.getByName(s), false));
        for (String s : remote) assertFalse(s, UdpTransport.isLocalNetwork(InetAddress.getByName(s), false));
        assertFalse(UdpTransport.isLocalNetwork(InetAddress.getByName("127.0.0.1"), false));
        assertTrue(UdpTransport.isLocalNetwork(InetAddress.getByName("127.0.0.1"), true));
        assertFalse(UdpTransport.isLocalNetwork(null, true));
    }

    @Test public void internetAddressesAreRefusedAsTargetsAndNothingIsSentThere() throws Exception {
        UdpTransport prod = new UdpTransport(LO, 0, Collections.<InetSocketAddress>emptyList(), 50, 600, exec()); // production mode
        open.add(prod);
        assertFalse(prod.addDiscoveryTarget(new InetSocketAddress(InetAddress.getByName("8.8.8.8"), 47770)));
        assertFalse(prod.addDiscoveryTarget(new InetSocketAddress(LO, 9)));                     // loopback refused in production
        assertTrue(prod.addDiscoveryTarget(new InetSocketAddress(InetAddress.getByName("192.168.1.255"), 47770)));
        assertTrue(prod.refusedNonLocal >= 2);
    }

    @Test public void peersAtNonLocalSourceAddressesAreNeverLearned() throws Exception {
        // a production-mode node bound to loopback receives a perfectly valid HELLO, but from a loopback source: refused
        UdpTransport prod = new UdpTransport(LO, 0, Collections.<InetSocketAddress>emptyList(), 50, 600, exec());
        open.add(prod);
        try (DatagramSocket other = new DatagramSocket()) {
            byte[] hello = {'M', 'Y', 1, 0, 1, 2, 3, 4, 5, 6, 7, 8};
            other.send(new DatagramPacket(hello, hello.length, LO, prod.localPort()));
        }
        Thread.sleep(300);
        assertTrue(prod.peers().isEmpty());
        assertTrue(prod.refusedNonLocal >= 1);
    }

    @Test public void closedTransportReportsDownAndRefusesToSend() throws Exception {
        UdpTransport a = node(exec());
        a.close();
        assertFalse(a.isUp());
        assertFalse(a.send(new byte[5], null));
    }

    /** A - B - C on a line (A and C cannot hear each other). Encrypted chat crosses B; an eavesdropper peer sees only ciphertext. */
    @Test public void encryptedChatCrossesTwoHopsOverRealSockets() throws Exception {
        ScheduledExecutorService ea = exec(), eb = exec(), ec = exec();
        UdpTransport a = node(ea), b = node(eb), c = node(ec);
        link(a, b); link(b, c);
        final String message = "secret meet at the bridge at five";
        try (DatagramSocket eve = new DatagramSocket(0, LO)) {
            eve.setSoTimeout(200);
            // The eavesdropper announces itself to A like any peer, so A's broadcasts are delivered to it too.
            byte[] hello = {'M', 'Y', 1, 0, 9, 9, 9, 9, 9, 9, 9, 9};
            eve.send(new DatagramPacket(hello, hello.length, LO, a.localPort()));

            byte[] key = ChannelCrypto.generateKey();
            final SecureText ta = new SecureText(new ChannelCrypto(key), System::currentTimeMillis);
            final SecureText tc = new SecureText(new ChannelCrypto(key), System::currentTimeMillis);
            final List<String> got = new CopyOnWriteArrayList<>();
            MeshRouter ra = router(ea, a, null), rb = router(eb, b, null);
            router(ec, c, (type, payload, from) -> { SecureText.Received r = tc.open(payload); if (r != null) got.add(r.text); });
            assertTrue(await(() -> a.peers().size() == 2 && b.peers().size() == 2 && c.peers().size() == 1, 3000));

            final byte[] sealed = ta.seal(message);
            ea.execute(() -> ra.originate(MeshRouter.TYPE_CHAT, sealed));
            assertTrue("delivered across B", await(() -> got.size() == 1, 3000));
            assertEquals(message, got.get(0));
            assertEquals("B relayed exactly once", 1, rb.relayed);

            // Everything the eavesdropper captured: beacons and the data packet. None may reveal the text.
            List<byte[]> captured = new ArrayList<>();
            byte[] buf = new byte[2000];
            while (true) {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                try { eve.receive(dp); } catch (SocketTimeoutException e) { break; }
                captured.add(Arrays.copyOfRange(dp.getData(), 0, dp.getLength()));
            }
            int dataPackets = 0;
            for (byte[] d : captured) {
                if (d.length > 12 && d[3] == 1) dataPackets++;
                String raw = new String(d, StandardCharsets.ISO_8859_1);
                assertFalse("plaintext leaked on the wire", raw.contains("secret") || raw.contains("bridge") || raw.contains("five"));
            }
            assertTrue("eavesdropper should have captured the data packet, got " + dataPackets, dataPackets >= 1);
        }
    }

    @Test public void livePushToTalkCrossesTwoHopsOverRealSockets() throws Exception {
        ScheduledExecutorService ea = exec(), eb = exec(), ec = exec();
        UdpTransport a = node(ea), b = node(eb), c = node(ec);
        link(a, b); link(b, c);
        byte[] key = ChannelCrypto.generateKey();
        final List<byte[]> played = new CopyOnWriteArrayList<>();
        final VoiceReceiver rx = new VoiceReceiver(new ChannelCrypto(key), new FloorControl(System::currentTimeMillis), System::currentTimeMillis,
            new VoiceReceiver.Listener() {
                public void onBurstStart(String id) { }
                public void onFrames(String id, VoicePacket.Codec codec, List<byte[]> frames) { played.addAll(frames); }
                public void onBurstEnd(String id, int lost) { }
            }, 3, 150, 200);
        final MeshRouter ra = router(ea, a, null);
        router(eb, b, null);
        router(ec, c, (type, payload, from) -> { if (type == MeshRouter.TYPE_VOICE) rx.onWire(payload); });
        ec.scheduleWithFixedDelay(rx::tick, 20, 20, TimeUnit.MILLISECONDS);
        assertTrue(await(() -> a.peers().size() == 1 && c.peers().size() == 1, 3000));

        final VoiceSender tx = new VoiceSender(new ChannelCrypto(key), w -> ra.originate(MeshRouter.TYPE_VOICE, w), VoicePacket.Codec.OPUS_16K_MONO, 2, 10);
        ea.execute(tx::start);
        for (int i = 0; i < 40; i++) {
            final int k = i;
            ea.schedule(() -> tx.pushFrame(new byte[] {(byte) k, 1, 2, 3, 4, 5}), 20L * (i + 1), TimeUnit.MILLISECONDS);
        }
        ea.schedule(tx::stop, 20L * 42, TimeUnit.MILLISECONDS);
        assertTrue("heard " + played.size(), await(() -> played.size() >= 40, 4000));
        assertEquals(40, played.size());
        for (int i = 0; i < 40; i++) assertEquals(i, played.get(i)[0] & 0xFF);
    }

    private static MeshRouter router(ScheduledExecutorService ex, Transport t, MeshRouter.Listener l) {
        final MeshRouter[] holder = new MeshRouter[1];
        // construct on the executor thread so all router state is confined to it
        try {
            ex.submit(() -> holder[0] = new MeshRouter(Collections.singletonList(t), System::currentTimeMillis,
                (d, r) -> ex.schedule(r, d, TimeUnit.MILLISECONDS), new Random(), l == null ? (type, p, f) -> { } : l)).get();
        } catch (Exception e) { throw new RuntimeException(e); }
        return holder[0];
    }
}
