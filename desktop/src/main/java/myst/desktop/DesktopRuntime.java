package myst.desktop;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import myst.core.Transport;
import myst.mesh.MeshRouter;
import myst.net.LanTargets;
import myst.net.UdpTransport;
import myst.session.MystSession;
import myst.session.Ports;

/** Network side of the desktop app: one UDP LAN transport and the mesh router, confined to a single thread. */
final class DesktopRuntime {
    private final MystSession session;
    private final int port;
    private final boolean allowLoopback;           // development only: lets two copies talk on one machine
    private final List<Integer> extraPeerPorts;
    private final ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "myst-net"); t.setDaemon(true); return t; });
    private UdpTransport lan;
    private MeshRouter router;

    DesktopRuntime(MystSession session, int port, boolean allowLoopback, List<Integer> extraPeerPorts) {
        this.session = session; this.port = port; this.allowLoopback = allowLoopback; this.extraPeerPorts = extraPeerPorts;
    }

    /** Throws SocketException if the port is taken. */
    void start() throws SocketException {
        lan = new UdpTransport(anyAddress(), port, targets(), 1_000, 6_000, ex, allowLoopback);
        router = new MeshRouter(java.util.Collections.<Transport>singletonList(lan), System::currentTimeMillis,
            (d, r) -> ex.schedule(r, d, TimeUnit.MILLISECONDS), null, (type, payload, from) -> session.onMeshPacket(type, payload, from));
        session.setOutbound(new Ports.Outbound() {
            @Override public void send(int type, byte[] payload) { ex.execute(() -> router.originate(type, payload)); }
            @Override public int nearby() { return lan.peers().size(); }
        });
        ex.scheduleWithFixedDelay(() -> { session.tickVoice(); session.store.sweep(); }, 20, 20, TimeUnit.MILLISECONDS);
        ex.scheduleWithFixedDelay(session::maintenance, 10, 10, TimeUnit.SECONDS);
        ex.scheduleWithFixedDelay(() -> targets().forEach(lan::addDiscoveryTarget), 5, 5, TimeUnit.SECONDS);   // networks come and go
    }

    /** Devices added by hand (memory only, gone on exit). Used when broadcasts don't get through, e.g. a phone dropping them. */
    private final java.util.Set<InetSocketAddress> manual = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Send discovery straight to this device. Only dotted IPv4 on the local network is accepted (no DNS lookups, nothing public). */
    boolean addDevice(String ip) {
        if (ip == null || !ip.trim().matches("(\\d{1,3}\\.){3}\\d{1,3}")) return false;
        try {
            InetSocketAddress a = new InetSocketAddress(InetAddress.getByName(ip.trim()), port);
            UdpTransport l = lan;
            if (l == null || !l.addDiscoveryTarget(a)) return false;
            manual.add(a); return true;
        } catch (java.net.UnknownHostException e) { return false; }
    }

    private List<InetSocketAddress> targets() {
        List<InetSocketAddress> t = new ArrayList<>(LanTargets.broadcast(port));
        t.addAll(manual);
        if (allowLoopback) for (int p : extraPeerPorts) t.add(new InetSocketAddress("127.0.0.1", p));
        return t;
    }

    private static InetAddress anyAddress() { try { return InetAddress.getByName("0.0.0.0"); } catch (java.net.UnknownHostException e) { throw new IllegalStateException(e); } }

    int relayedCount() { MeshRouter r = router; return r == null ? 0 : r.relayed; }

    void stop() {
        session.setOutbound(null);
        ex.execute(() -> { if (lan != null) lan.close(); if (router != null) router.wipe(); });
    }
}
