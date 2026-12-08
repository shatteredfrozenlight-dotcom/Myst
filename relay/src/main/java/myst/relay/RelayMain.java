package myst.relay;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import myst.core.Transport;
import myst.mesh.MeshRouter;
import myst.net.LanTargets;
import myst.net.UdpTransport;

/**
 * Headless Myst relay for an always-on box (router, mini PC, Raspberry Pi, old phone is covered by the app's relay mode).
 * It forwards encrypted packets between the phones on its LAN, which also fixes Wi-Fi networks that stop phones from
 * seeing each other directly (client isolation), and optionally bridges to another relay over the internet.
 * It holds no channel key, decrypts nothing, stores nothing, logs nothing but counts.
 *
 *   java -jar myst-relay.jar [--port 47770] [--bind 0.0.0.0] [--status-seconds 60]
 *                            [--bridge host:port ... --bridge-key-file FILE [--bridge-port 47771]]
 *   java -jar myst-relay.jar --generate-key        (prints a new bridge key; give the same key to both relays)
 *
 * Without --bridge the relay is completely offline: it only ever talks to private/link-local addresses.
 */
public final class RelayMain {
    private RelayMain() {}

    public static void main(String[] args) throws Exception {
        int port = 47770, bridgePort = 47771; String bind = "0.0.0.0"; long statusSec = 60;
        List<String> bridges = new ArrayList<>(); String keyFile = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--generate-key": { byte[] k = new byte[32]; new SecureRandom().nextBytes(k); System.out.println(hex(k)); return; }
                case "--port": port = Integer.parseInt(args[++i]); break;
                case "--bind": bind = args[++i]; break;
                case "--bridge": bridges.add(args[++i]); break;
                case "--bridge-port": bridgePort = Integer.parseInt(args[++i]); break;
                case "--bridge-key-file": keyFile = args[++i]; break;
                case "--status-seconds": statusSec = Long.parseLong(args[++i]); break;
                default: System.err.println("unknown option " + args[i]); System.exit(2);
            }
        }
        if (bridges.isEmpty() != (keyFile == null)) { System.err.println("--bridge and --bridge-key-file must be used together"); System.exit(2); }

        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "myst-relay"); t.setDaemon(false); return t; });
        UdpTransport lan = new UdpTransport(InetAddress.getByName(bind), port, LanTargets.broadcast(port), 1_000, 6_000, ex);
        List<Transport> links = new ArrayList<>(); links.add(lan);
        BridgeTransport bridge = null;
        if (!bridges.isEmpty()) {
            bridge = new BridgeTransport(bridgePort, readKey(keyFile), bridges, 15_000, ex);
            links.add(bridge);
        }
        // The listener is a no-op: a relay never looks inside a packet.
        MeshRouter router = new MeshRouter(links, System::currentTimeMillis, (d, r) -> ex.schedule(r, d, TimeUnit.MILLISECONDS), new Random(), (t, p, f) -> { });
        final BridgeTransport br = bridge;
        ex.scheduleWithFixedDelay(() -> { LanTargets.broadcast(lan.localPort()).forEach(lan::addDiscoveryTarget); }, 5, 5, TimeUnit.SECONDS);
        ex.scheduleWithFixedDelay(() -> System.out.println("relay: " + lan.peers().size() + " nearby"
            + (br == null ? "" : ", bridge " + br.peers().size() + " endpoint(s)")
            + ", " + router.delivered + " received, " + router.relayed + " passed on"), statusSec, statusSec, TimeUnit.SECONDS);
        System.out.println("relay running on UDP " + port + (bridge == null ? " (offline: LAN only)" : " with internet bridge on UDP " + bridgePort));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { lan.close(); if (br != null) br.close(); router.wipe(); }));
    }

    static byte[] readKey(String path) throws Exception {
        String t = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8).trim();
        if (t.length() >= 32 && t.length() % 2 == 0 && t.matches("[0-9a-fA-F]+")) {
            byte[] k = new byte[t.length() / 2];
            for (int i = 0; i < k.length; i++) k[i] = (byte) Integer.parseInt(t.substring(2 * i, 2 * i + 2), 16);
            return k;
        }
        byte[] k = t.getBytes(StandardCharsets.UTF_8);
        if (k.length < 16) throw new IllegalArgumentException("bridge key too short");
        return k;
    }

    private static String hex(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
}
