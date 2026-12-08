package myst.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import myst.core.Transport;
import myst.core.TransportCaps;

/**
 * Shared-LAN transport over UDP: works on any Wi-Fi network without internet (a phone hotspot, a travel router).
 *
 * Datagram layout: ['M','Y'][version=1][kind u8][instanceId 8][payload...]
 *   kind 0 = HELLO beacon (no payload), kind 1 = DATA (an opaque, already-encrypted mesh frame).
 * Peers are discovered by their beacons, which are sent to every "discovery target" (on a real LAN: the subnet
 * broadcast address or a multicast group; in tests: explicit loopback addresses). The instance id is random per run,
 * so a restarted device looks like a new device. A peer disappears after {@code peerExpiryMs} of silence.
 *
 * What a LAN observer learns: that a Myst instance exists at an IP address, and the size/timing of its packets.
 * Payload contents are end-to-end encrypted one layer up.
 *
 * Received frames are delivered on {@code callbackExecutor} (use the same single thread as the MeshRouter).
 */
public final class UdpTransport implements Transport {
    public static final int MAX_FRAME = 1400;
    private static final int KIND_HELLO = 0, KIND_DATA = 1;
    private static final int HEADER = 3 + 1 + 8;
    private static final SecureRandom RNG = new SecureRandom();

    private final DatagramSocket socket;
    private final byte[] instanceId = new byte[8];
    private final String selfName;
    private final List<InetSocketAddress> discoveryTargets;
    private final long beaconMs, peerExpiryMs;
    private final Executor callbackExecutor;
    private final ScheduledExecutorService beacon = Executors.newSingleThreadScheduledExecutor(daemon("myst-udp-beacon"));
    private final Thread rx;
    private final Map<String, InetSocketAddress> addr = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();
    private volatile Receiver receiver;
    private volatile boolean closed;

    public int ignoredDatagrams, refusedNonLocal;
    private final boolean allowLoopback;

    /**
     * LAN-only guard. Android requires the INTERNET permission for ANY socket, so the OS cannot keep this app off the
     * internet; this code does: it never sends to, and never accepts peers from, an address that is not on the local
     * network. Allowed: RFC1918 private (10/8, 172.16/12, 192.168/16), link-local (169.254/16, fe80::/10), IPv6 unique-local
     * (fc00::/7), the limited broadcast 255.255.255.255, and administratively-scoped multicast (239/8, ff02::/16).
     * Loopback is allowed only when constructed for tests.
     */
    public static boolean isLocalNetwork(InetAddress a, boolean allowLoopback) {
        if (a == null) return false;
        if (a.isLoopbackAddress()) return allowLoopback;
        if (a.isAnyLocalAddress()) return false;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
            if (a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;     // 10/8, 172.16/12, 192.168/16, 169.254/16
            if (b0 == 255 && b1 == 255 && (b[2] & 0xFF) == 255 && (b[3] & 0xFF) == 255) return true; // limited broadcast
            return b0 == 239;                                                       // admin-scoped multicast
        }
        if (b.length == 16) {
            int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
            if (a.isLinkLocalAddress()) return true;                                // fe80::/10
            if ((b0 & 0xFE) == 0xFC) return true;                                   // fc00::/7 unique local
            return b0 == 0xFF && (b1 & 0x0F) == 0x02;                               // ff02::/16 link-local multicast
        }
        return false;
    }

    /** Production constructor: loopback targets and peers are refused. */
    public UdpTransport(InetAddress bindAddress, int port, Collection<InetSocketAddress> discoveryTargets,
                        long beaconMs, long peerExpiryMs, Executor callbackExecutor) throws SocketException {
        this(bindAddress, port, discoveryTargets, beaconMs, peerExpiryMs, callbackExecutor, false);
    }

    /** [allowLoopback] exists for tests that run several nodes on one machine. */
    public UdpTransport(InetAddress bindAddress, int port, Collection<InetSocketAddress> discoveryTargets,
                        long beaconMs, long peerExpiryMs, Executor callbackExecutor, boolean allowLoopback) throws SocketException {
        this.allowLoopback = allowLoopback;
        this.socket = new DatagramSocket(new InetSocketAddress(bindAddress, port));
        this.discoveryTargets = new ArrayList<>();
        for (InetSocketAddress t : discoveryTargets) addDiscoveryTarget(t);
        this.beaconMs = beaconMs; this.peerExpiryMs = peerExpiryMs; this.callbackExecutor = callbackExecutor;
        RNG.nextBytes(instanceId);
        this.selfName = hex(instanceId);
        this.rx = new Thread(this::receiveLoop, "myst-udp-rx");
        rx.setDaemon(true);
        rx.start();
        beacon.scheduleWithFixedDelay(this::sendHello, 0, beaconMs, TimeUnit.MILLISECONDS);
    }

    public int localPort() { return socket.getLocalPort(); }
    public String selfId() { return selfName; }

    /** Add a discovery target (e.g. when the app learns the hotspot's broadcast address). */
    public synchronized boolean addDiscoveryTarget(InetSocketAddress t) {
        if (t == null || t.isUnresolved() || !isLocalNetwork(t.getAddress(), allowLoopback)) { refusedNonLocal++; return false; }
        if (!discoveryTargets.contains(t)) discoveryTargets.add(t);
        return true;
    }

    @Override public TransportCaps caps() { return new TransportCaps("lan", TransportCaps.Delivery.DATAGRAM, MAX_FRAME, 20_000, false); }
    @Override public boolean isUp() { return !closed && !socket.isClosed(); }

    @Override public Set<String> peers() {
        long now = System.currentTimeMillis();
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, Long> e : lastSeen.entrySet()) {
            if (now - e.getValue() > peerExpiryMs) { lastSeen.remove(e.getKey()); addr.remove(e.getKey()); }
            else out.add(e.getKey());
        }
        return out;
    }

    @Override public void setReceiver(Receiver r) { this.receiver = r; }

    /** Unicast to [to], or to every known peer if [to] is null. Returns false if nothing was sent. */
    @Override public boolean send(byte[] frame, String to) {
        if (!isUp() || frame == null || frame.length == 0 || frame.length > MAX_FRAME) return false;
        byte[] d = datagram(KIND_DATA, frame);
        if (to != null) {
            InetSocketAddress a = addr.get(to);
            return a != null && raw(d, a);
        }
        boolean any = false;
        for (String p : peers()) { InetSocketAddress a = addr.get(p); if (a != null) any |= raw(d, a); }
        return any;
    }

    public void close() {
        closed = true;
        beacon.shutdownNow();
        socket.close();
    }

    private void sendHello() {
        if (closed) return;
        byte[] d = datagram(KIND_HELLO, new byte[0]);
        List<InetSocketAddress> targets;
        synchronized (this) { targets = new ArrayList<>(discoveryTargets); }
        for (InetSocketAddress t : targets) raw(d, t);
    }

    private byte[] datagram(int kind, byte[] payload) {
        byte[] d = new byte[HEADER + payload.length];
        d[0] = 'M'; d[1] = 'Y'; d[2] = 1; d[3] = (byte) kind;
        System.arraycopy(instanceId, 0, d, 4, 8);
        System.arraycopy(payload, 0, d, HEADER, payload.length);
        return d;
    }

    private boolean raw(byte[] d, InetSocketAddress to) {
        if (to == null || to.isUnresolved() || !isLocalNetwork(to.getAddress(), allowLoopback)) { refusedNonLocal++; return false; }
        try { socket.send(new DatagramPacket(d, d.length, to)); return true; }
        catch (IOException e) { return false; }
    }

    private void receiveLoop() {
        byte[] buf = new byte[MAX_FRAME + HEADER + 64];
        while (!closed) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try { socket.receive(p); } catch (IOException e) { if (closed) return; continue; }
            byte[] d = Arrays.copyOfRange(p.getData(), p.getOffset(), p.getOffset() + p.getLength());
            if (d.length < HEADER || d[0] != 'M' || d[1] != 'Y' || d[2] != 1) { ignoredDatagrams++; continue; }
            if (!isLocalNetwork(p.getAddress(), allowLoopback)) { refusedNonLocal++; continue; } // never learn a non-LAN peer
            byte[] id = Arrays.copyOfRange(d, 4, 12);
            if (Arrays.equals(id, instanceId)) continue; // our own broadcast
            String peer = hex(id);
            int kind = d[3] & 0xFF;
            if (kind == KIND_HELLO) {
                if (d.length != HEADER) { ignoredDatagrams++; continue; }
                addr.put(peer, new InetSocketAddress(p.getAddress(), p.getPort()));
                lastSeen.put(peer, System.currentTimeMillis());
            } else if (kind == KIND_DATA && d.length > HEADER && d.length - HEADER <= MAX_FRAME) {
                // Data from a peer we have not heard a beacon from yet still counts as presence.
                addr.put(peer, new InetSocketAddress(p.getAddress(), p.getPort()));
                lastSeen.put(peer, System.currentTimeMillis());
                final Receiver r = receiver;
                if (r != null) {
                    final byte[] frame = Arrays.copyOfRange(d, HEADER, d.length);
                    callbackExecutor.execute(() -> r.onFrame(peer, frame));
                }
            } else ignoredDatagrams++;
        }
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> { Thread t = new Thread(r, name); t.setDaemon(true); return t; };
    }

    private static String hex(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
}
