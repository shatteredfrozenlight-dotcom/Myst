package myst.relay;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import myst.core.Transport;
import myst.core.TransportCaps;

/**
 * OPT-IN link between two relays over any IP network, including the internet, so two separate offline sites can share
 * one mesh. It exists only in the relay program, never in the phone app (which refuses non-LAN addresses).
 *
 * Datagram: ['M','B',1][mac 16][frame...], mac = first 16 bytes of HMAC-SHA256(bridgeKey, "myst-bridge-v1" || frame).
 * An empty frame is a keep-alive (holds NAT mappings open). Datagrams with a bad MAC, from an address that is not a
 * configured endpoint, or oversized are dropped before anything else looks at them. The frames carried are already
 * end-to-end encrypted channel traffic; the bridge key only keeps strangers from injecting junk.
 *
 * What the other end and network observers learn: your relay's IP address, and the size and timing of packets.
 * Not the content, the channel, or who is talking.
 */
public final class BridgeTransport implements Transport {
    public static final int MAX_FRAME = 1400;
    private static final byte[] LABEL = "myst-bridge-v1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private final DatagramSocket socket;
    private final byte[] key;
    private final List<String> endpointNames = new ArrayList<>();
    private final List<InetSocketAddress> resolved = new ArrayList<>();
    private final Executor callbackExecutor;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "myst-bridge-timer"); t.setDaemon(true); return t; });
    private final Thread rx;
    private volatile Receiver receiver;
    private volatile boolean closed;
    public volatile int droppedBadMac, droppedUnknownSource, droppedMalformed;

    /** endpoints are "host:port" strings, re-resolved every minute so dynamic DNS names keep working. */
    public BridgeTransport(int localPort, byte[] bridgeKey, List<String> endpoints, long keepAliveMs, Executor callbackExecutor) throws IOException {
        if (bridgeKey == null || bridgeKey.length < 16) throw new IllegalArgumentException("bridge key must be at least 16 bytes");
        if (endpoints.isEmpty()) throw new IllegalArgumentException("need at least one endpoint");
        this.key = bridgeKey.clone();
        this.endpointNames.addAll(endpoints);
        this.callbackExecutor = callbackExecutor;
        this.socket = new DatagramSocket(localPort);
        resolve();
        rx = new Thread(this::receiveLoop, "myst-bridge-rx");
        rx.setDaemon(true);
        rx.start();
        timer.scheduleWithFixedDelay(this::keepAlive, 0, keepAliveMs, TimeUnit.MILLISECONDS);
        timer.scheduleWithFixedDelay(this::resolve, 60, 60, TimeUnit.SECONDS);
    }

    public int localPort() { return socket.getLocalPort(); }

    @Override public TransportCaps caps() { return new TransportCaps("bridge", TransportCaps.Delivery.DATAGRAM, MAX_FRAME, 2_000, false); }
    @Override public boolean isUp() { return !closed && !socket.isClosed(); }

    /** Every configured endpoint is a peer: we cannot know in advance whether it is reachable, and sending is harmless. */
    @Override public synchronized Set<String> peers() {
        Set<String> s = new LinkedHashSet<>();
        for (InetSocketAddress a : resolved) s.add(name(a));
        return s;
    }

    @Override public void setReceiver(Receiver r) { this.receiver = r; }

    @Override public boolean send(byte[] frame, String to) {
        if (!isUp() || frame == null || frame.length == 0 || frame.length > MAX_FRAME) return false;
        byte[] d = pack(frame);
        boolean any = false;
        synchronized (this) {
            for (InetSocketAddress a : resolved) if (to == null || name(a).equals(to)) any |= raw(d, a);
        }
        return any;
    }

    public void close() { closed = true; timer.shutdownNow(); socket.close(); }

    private void keepAlive() { if (closed) return; byte[] d = pack(new byte[0]); synchronized (this) { for (InetSocketAddress a : resolved) raw(d, a); } }

    private synchronized void resolve() {
        List<InetSocketAddress> r = new ArrayList<>();
        for (String e : endpointNames) {
            try {
                int c = e.lastIndexOf(':');
                InetSocketAddress a = new InetSocketAddress(InetAddress.getByName(e.substring(0, c)), Integer.parseInt(e.substring(c + 1)));
                if (!a.isUnresolved()) r.add(a);
            } catch (Exception ex) { /* unreachable DNS: keep trying next time */ }
        }
        if (!r.isEmpty() || resolved.isEmpty()) { resolved.clear(); resolved.addAll(r); }
    }

    private static String name(InetSocketAddress a) { return "bridge:" + a.getAddress().getHostAddress() + ":" + a.getPort(); }

    private byte[] mac(byte[] frame) {
        try {
            Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(key, "HmacSHA256"));
            m.update(LABEL); m.update(frame);
            return Arrays.copyOf(m.doFinal(), 16);
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private byte[] pack(byte[] frame) {
        byte[] d = new byte[3 + 16 + frame.length];
        d[0] = 'M'; d[1] = 'B'; d[2] = 1;
        System.arraycopy(mac(frame), 0, d, 3, 16);
        System.arraycopy(frame, 0, d, 19, frame.length);
        return d;
    }

    private boolean raw(byte[] d, InetSocketAddress to) {
        try { socket.send(new DatagramPacket(d, d.length, to)); return true; } catch (IOException e) { return false; }
    }

    private void receiveLoop() {
        byte[] buf = new byte[MAX_FRAME + 19 + 64];
        while (!closed) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try { socket.receive(p); } catch (IOException e) { if (closed) return; continue; }
            if (p.getLength() < 19 || p.getLength() > MAX_FRAME + 19) { droppedMalformed++; continue; }
            // Only configured endpoints may talk to us (compare address, not port: NATs may remap the port).
            boolean known;
            synchronized (this) { known = false; for (InetSocketAddress a : resolved) if (a.getAddress().equals(p.getAddress())) known = true; }
            if (!known) { droppedUnknownSource++; continue; }
            byte[] d = Arrays.copyOfRange(p.getData(), p.getOffset(), p.getOffset() + p.getLength());
            if (d[0] != 'M' || d[1] != 'B' || d[2] != 1) { droppedMalformed++; continue; }
            byte[] frame = Arrays.copyOfRange(d, 19, d.length);
            if (!MessageDigest.isEqual(Arrays.copyOfRange(d, 3, 19), mac(frame))) { droppedBadMac++; continue; }
            if (frame.length == 0) continue;                       // keep-alive
            String n = null;
            synchronized (this) { for (InetSocketAddress a : resolved) if (a.getAddress().equals(p.getAddress())) { n = name(a); break; } }
            final String from = n == null ? "bridge:?" : n;
            final Receiver r = receiver;
            if (r != null) callbackExecutor.execute(() -> r.onFrame(from, frame));
        }
    }
}
