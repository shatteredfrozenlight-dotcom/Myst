package myst.relay;

import static org.junit.Assert.*;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import myst.core.Transport;
import myst.mesh.MeshRouter;
import myst.net.UdpTransport;
import org.junit.After;
import org.junit.Test;

public class BridgeRelayTest {
    private final List<AutoCloseable> toClose = new ArrayList<>();
    private final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes();

    @After public void cleanup() throws Exception { for (AutoCloseable c : toClose) c.close(); }

    private static InetSocketAddress lo(int port) { return new InetSocketAddress("127.0.0.1", port); }

    private static final class Node {
        final ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        UdpTransport lan; BridgeTransport bridge; MeshRouter router;
        final BlockingQueue<byte[]> got = new LinkedBlockingQueue<>();
    }

    private Node node(List<InetSocketAddress> lanTargets, BridgeTransport[] bridgeOut, Integer bridgePort, byte[] key, List<String> endpoints) throws Exception {
        Node n = new Node();
        n.lan = new UdpTransport(InetAddress.getByName("127.0.0.1"), 0, lanTargets, 100, 3000, n.ex, true);
        List<Transport> links = new ArrayList<>(); links.add(n.lan);
        if (endpoints != null) { n.bridge = new BridgeTransport(bridgePort, key, endpoints, 200, n.ex); links.add(n.bridge); toClose.add(n.bridge::close); }
        n.router = new MeshRouter(links, System::currentTimeMillis, (d, r) -> n.ex.schedule(r, d, TimeUnit.MILLISECONDS), new Random(), (t, p, f) -> n.got.add(p));
        toClose.add(n.lan::close);
        return n;
    }

    private static int freeUdpPort() throws Exception { try (java.net.DatagramSocket s = new java.net.DatagramSocket(0)) { return s.getLocalPort(); } }

    /** Site A: phone + relay. Site B: phone + relay. The phones can only reach each other through the two relays and the bridge. */
    private Node[] twoSites(byte[] keyA, byte[] keyB) throws Exception {
        int bA = freeUdpPort(), bB = freeUdpPort();
        // relays first (their LAN port is chosen by the OS), then phones that point at them, then tell the relays about the phones
        Node relayA = node(Collections.<InetSocketAddress>emptyList(), null, bA, keyA, Arrays.asList("127.0.0.1:" + bB));
        Node relayB = node(Collections.<InetSocketAddress>emptyList(), null, bB, keyB, Arrays.asList("127.0.0.1:" + bA));
        Node phoneA = node(Arrays.asList(lo(relayA.lan.localPort())), null, null, null, null);
        Node phoneB = node(Arrays.asList(lo(relayB.lan.localPort())), null, null, null, null);
        relayA.lan.addDiscoveryTarget(lo(phoneA.lan.localPort()));
        relayB.lan.addDiscoveryTarget(lo(phoneB.lan.localPort()));
        long end = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < end && (phoneA.lan.peers().isEmpty() || phoneB.lan.peers().isEmpty() || relayA.lan.peers().isEmpty())) Thread.sleep(20);
        assertFalse(phoneA.lan.peers().isEmpty()); assertFalse(phoneB.lan.peers().isEmpty());
        return new Node[] {phoneA, relayA, relayB, phoneB};
    }

    @Test public void twoOfflineSitesShareOneMeshThroughTheBridge() throws Exception {
        Node[] n = twoSites(KEY, KEY);
        byte[] msg = "sealed-bytes-from-site-A".getBytes();
        assertTrue(n[0].router.originate(MeshRouter.TYPE_CHAT, msg));
        byte[] got = n[3].got.poll(3, TimeUnit.SECONDS);
        assertNotNull("site B phone received it", got);
        assertArrayEquals(msg, got);
        assertTrue("relays passed it on", n[1].router.relayed >= 1 && n[2].router.relayed >= 1);
        assertEquals("the sender does not get its own packet back", 0, n[0].got.size());
    }

    @Test public void messagesFlowBothWays() throws Exception {
        Node[] n = twoSites(KEY, KEY);
        n[3].router.originate(MeshRouter.TYPE_CHAT, "from B".getBytes());
        assertArrayEquals("from B".getBytes(), n[0].got.poll(3, TimeUnit.SECONDS));
    }

    @Test public void relaysWithDifferentBridgeKeysDoNotPassTrafficAndCountTheJunk() throws Exception {
        Node[] n = twoSites(KEY, "ffffffffffffffffffffffffffffffff".getBytes());
        n[0].router.originate(MeshRouter.TYPE_CHAT, "should not cross".getBytes());
        assertNull(n[3].got.poll(1500, TimeUnit.MILLISECONDS));
        assertTrue(n[2].bridge.droppedBadMac > 0);
    }

    @Test public void bridgeDropsDatagramsFromStrangersAndTamperedOnes() throws Exception {
        int p = freeUdpPort();
        Node r = node(Collections.<InetSocketAddress>emptyList(), null, p, KEY, Arrays.asList("10.255.255.1:9"));   // nobody real
        try (java.net.DatagramSocket attacker = new java.net.DatagramSocket()) {
            byte[] junk = new byte[60]; junk[0] = 'M'; junk[1] = 'B'; junk[2] = 1;
            attacker.send(new java.net.DatagramPacket(junk, junk.length, new InetSocketAddress("127.0.0.1", p)));
            Thread.sleep(300);
        }
        assertTrue("source not in the endpoint list", r.bridge.droppedUnknownSource > 0);
        assertEquals(0, r.got.size());
    }

    @Test public void bridgeRefusesWeakKeyAndNoEndpoints() throws Exception {
        try { new BridgeTransport(0, new byte[8], Arrays.asList("127.0.0.1:1"), 1000, Runnable::run); fail(); } catch (IllegalArgumentException expected) { }
        try { new BridgeTransport(0, KEY, Collections.<String>emptyList(), 1000, Runnable::run); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void tamperedBridgeFrameIsRejected() throws Exception {
        // two bridges on loopback; a third party that knows the address but not the key sends a well-formed packet
        int a = freeUdpPort();
        BlockingQueue<byte[]> got = new LinkedBlockingQueue<>();
        BridgeTransport t = new BridgeTransport(a, KEY, Arrays.asList("127.0.0.1:" + freeUdpPort()), 10_000, Runnable::run);
        toClose.add(t::close);
        t.setReceiver((f, fr) -> got.add(fr));
        byte[] d = new byte[19 + 5]; d[0] = 'M'; d[1] = 'B'; d[2] = 1; Arrays.fill(d, 3, 19, (byte) 7); Arrays.fill(d, 19, 24, (byte) 1);
        try (java.net.DatagramSocket s = new java.net.DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            s.send(new java.net.DatagramPacket(d, d.length, new InetSocketAddress("127.0.0.1", a)));
            Thread.sleep(300);
        }
        assertEquals(0, got.size());
        assertTrue(t.droppedBadMac > 0);
    }
}
