package myst.mesh;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class MeshRouterTest {
    private static List<SimNet.Node> line(SimNet net, int n) {
        List<SimNet.Node> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(net.addNode("n" + i));
        for (int i = 0; i + 1 < n; i++) net.link(l.get(i), l.get(i + 1));
        for (SimNet.Node x : l) x.start();
        return l;
    }

    @Test public void chatCrossesSixHopsOnALine() {
        SimNet net = new SimNet(1);
        List<SimNet.Node> l = line(net, 8); // 7 hops end to end
        assertTrue(l.get(0).router.originate(MeshRouter.TYPE_CHAT, "hello".getBytes()));
        net.runUntilIdle();
        for (int i = 1; i < 8; i++) assertEquals("node " + i, 1, l.get(i).receivedChat.size());
        assertEquals("sender does not deliver to itself", 0, l.get(0).receivedChat.size());
    }

    @Test public void ttlLimitsReach() {
        SimNet net = new SimNet(2);
        List<SimNet.Node> l = line(net, 10);
        l.get(0).router.originate(MeshRouter.TYPE_CHAT, "x".getBytes());
        net.runUntilIdle();
        for (int i = 1; i <= 7; i++) assertEquals("node " + i, 1, l.get(i).receivedChat.size());
        for (int i = 8; i < 10; i++) assertEquals("beyond ttl, node " + i, 0, l.get(i).receivedChat.size());
    }

    @Test public void voiceHasSmallerReach() {
        SimNet net = new SimNet(3);
        List<SimNet.Node> l = line(net, 8);
        l.get(0).router.originate(MeshRouter.TYPE_VOICE, "v".getBytes());
        net.runUntilIdle();
        for (int i = 1; i <= 3; i++) assertEquals(1, l.get(i).receivedVoice.size());
        for (int i = 4; i < 8; i++) assertEquals(0, l.get(i).receivedVoice.size());
    }

    @Test public void loopsDeliverOnceAndTransmissionsAreBounded() {
        SimNet net = new SimNet(4);
        // fully connected 6 nodes: worst case for loops
        List<SimNet.Node> l = new ArrayList<>();
        for (int i = 0; i < 6; i++) l.add(net.addNode("n" + i));
        for (int i = 0; i < 6; i++) for (int j = i + 1; j < 6; j++) net.link(l.get(i), l.get(j));
        for (SimNet.Node x : l) x.start();
        l.get(0).router.originate(MeshRouter.TYPE_CHAT, "all".getBytes());
        net.runUntilIdle();
        for (int i = 1; i < 6; i++) assertEquals(1, l.get(i).receivedChat.size());
        // each node sends to at most (degree) peers once: 6 * 5 = 30
        assertTrue("transmissions " + net.transmissions, net.transmissions <= 30);
        int dups = 0; for (SimNet.Node x : l) dups += x.router.droppedDuplicate;
        assertTrue(dups > 0);
    }

    @Test public void partitionBlocksAndBridgeHeals() {
        SimNet net = new SimNet(5);
        List<SimNet.Node> l = line(net, 6);
        net.unlink(l.get(2), l.get(3));
        l.get(0).router.originate(MeshRouter.TYPE_CHAT, "a".getBytes());
        net.runUntilIdle();
        assertEquals(1, l.get(2).receivedChat.size());
        assertEquals(0, l.get(3).receivedChat.size());
        net.link(l.get(2), l.get(3));
        l.get(0).router.originate(MeshRouter.TYPE_CHAT, "b".getBytes());
        net.runUntilIdle();
        assertEquals(1, l.get(5).receivedChat.size());
    }

    @Test public void samePacketReplayedLaterIsDropped() {
        SimNet net = new SimNet(6);
        List<SimNet.Node> l = line(net, 3);
        byte[] frame = new byte[MeshRouter.HEADER + 1];
        frame[0] = MeshRouter.TYPE_CHAT; frame[1] = 5; frame[2] = 42; frame[MeshRouter.HEADER] = 7;
        l.get(0).send(frame, "n1"); // n0 injects raw frame into n1... via its own link
        net.runUntilIdle();
        int before = l.get(2).receivedChat.size();
        l.get(0).send(frame, "n1");
        net.runUntilIdle();
        assertEquals(1, before);
        assertEquals(1, l.get(2).receivedChat.size());
    }

    @Test public void malformedAndHostileFramesIgnored() {
        SimNet net = new SimNet(7);
        List<SimNet.Node> l = line(net, 2);
        Random r = new Random(9);
        for (int i = 0; i < 3000; i++) { byte[] g = new byte[r.nextInt(30)]; r.nextBytes(g); l.get(0).send(g, "n1"); net.now += 50; }
        net.runUntilIdle();
        // random bytes occasionally look like valid frames (type 1/2 + len>10); everything else must be dropped quietly
        assertTrue(l.get(1).router.droppedMalformed > 2000);
        byte[] huge = new byte[MeshRouter.HEADER + MeshRouter.MAX_PAYLOAD + 1]; huge[0] = 1; huge[1] = 3;
        int before = l.get(1).receivedChat.size();
        l.get(0).send(huge, "n1"); net.runUntilIdle();
        assertEquals(before, l.get(1).receivedChat.size());
        assertFalse(l.get(0).router.originate(MeshRouter.TYPE_CHAT, new byte[0]));
        assertFalse(l.get(0).router.originate(99, new byte[] {1}));
        assertFalse(l.get(0).router.originate(MeshRouter.TYPE_CHAT, new byte[MeshRouter.MAX_PAYLOAD + 1]));
    }

    @Test public void ttlAboveMaxIsClampedAndZeroDropped() {
        SimNet net = new SimNet(8);
        List<SimNet.Node> l = line(net, 12);
        byte[] f = new byte[MeshRouter.HEADER + 1]; f[0] = 1; f[1] = (byte) 255; f[2] = 1; f[MeshRouter.HEADER] = 1;
        l.get(0).send(f, "n1");
        net.runUntilIdle();
        assertEquals(1, l.get(7).receivedChat.size());      // n1 got ttl clamped to 7 => reaches n1..n7
        assertEquals(0, l.get(8).receivedChat.size());
        byte[] z = f.clone(); z[1] = 0; z[2] = 2;
        l.get(0).send(z, "n1"); net.runUntilIdle();
        assertEquals(1, l.get(1).receivedChat.size());
        assertEquals(1, l.get(1).router.droppedTtl);
    }

    @Test public void floodingNeighbourIsRateLimited() {
        SimNet net = new SimNet(9);
        List<SimNet.Node> l = line(net, 3);
        // attacker (n0) blasts 1000 distinct chat packets in one virtual second
        for (int i = 0; i < 1000; i++) {
            byte[] f = new byte[MeshRouter.HEADER + 1]; f[0] = 1; f[1] = 5;
            f[2] = (byte) (i >> 8); f[3] = (byte) i; f[MeshRouter.HEADER] = 1;
            net.schedule(i, () -> l.get(0).send(f, "n1"));
        }
        net.runUntilIdle();
        SimNet.Node n1 = l.get(1);
        assertTrue("delivered " + n1.receivedChat.size(), n1.receivedChat.size() <= 40); // burst 20 + 10/s
        assertTrue(n1.router.droppedRateLimit > 900);
        assertTrue("relayed " + n1.router.relayed, n1.router.relayed <= 40);
    }

    @Test public void relayDelayIsRandomizedButBounded() {
        // n2 first hears the packet after 2 hops (2 x 20ms latency) plus n1's random relay delay (0..100ms).
        Set<Long> distinct = new HashSet<>();
        for (int seed = 0; seed < 40; seed++) {
            SimNet net = new SimNet(100 + seed);
            List<SimNet.Node> l = line(net, 3);
            net.now = seed * 7;
            long start = net.now;
            l.get(0).router.originate(MeshRouter.TYPE_CHAT, ("t" + seed).getBytes());
            net.runUntilIdle();
            long heard = l.get(2).chatAt.get(0) - start;
            assertTrue("heard after " + heard, heard >= 40 && heard <= 140);
            distinct.add(heard);
        }
        assertTrue("delays should vary, saw " + distinct.size(), distinct.size() > 1);
    }

    /**
     * Measured with the same simulator (6x6 grid, corner origin, nodes within the 7-hop TTL, 200 msgs):
     * loss 0% -> 100%, 5% -> 99%, 10% -> 97%, 20% -> 84%, 30% -> 66%, 40% -> 45%.
     * Plain flooding has no retries, so heavy loss needs sender retransmission or gossip sync (future work).
     */
    @Test public void tenPercentLossStillReachesNearlyEveryoneInRange() {
        SimNet net = new SimNet(11);
        net.loss = 0.10;
        int w = 6, h = 6;
        SimNet.Node[][] g = new SimNet.Node[w][h];
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) g[x][y] = net.addNode("g" + x + "_" + y);
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) {
            if (x + 1 < w) net.link(g[x][y], g[x + 1][y]);
            if (y + 1 < h) net.link(g[x][y], g[x][y + 1]);
        }
        for (SimNet.Node n : net.nodes) n.start();
        int reached = 0, total = 0;
        for (int msg = 0; msg < 100; msg++) {
            for (SimNet.Node n : net.nodes) n.receivedChat.clear();
            g[0][0].router.originate(MeshRouter.TYPE_CHAT, ("m" + msg).getBytes());
            net.runUntilIdle();
            net.now += 1000;
            for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) {
                if ((x == 0 && y == 0) || x + y > MeshRouter.CHAT_TTL) continue;
                total++; if (!g[x][y].receivedChat.isEmpty()) reached++;
            }
        }
        double rate = reached / (double) total;
        assertTrue("delivery rate " + rate, rate > 0.93);
    }

    @Test public void downTransportDoesNotSend() {
        SimNet net = new SimNet(12);
        List<SimNet.Node> l = line(net, 3);
        l.get(1).up = false; // middle node's radio is off: it neither hears nor relays
        l.get(0).router.originate(MeshRouter.TYPE_CHAT, "x".getBytes());
        net.runUntilIdle();
        assertEquals(0, l.get(1).receivedChat.size());
        assertEquals(0, l.get(2).receivedChat.size());
        l.get(1).up = true;
        l.get(0).router.originate(MeshRouter.TYPE_CHAT, "y".getBytes());
        net.runUntilIdle();
        assertEquals(1, l.get(2).receivedChat.size());
    }
}
