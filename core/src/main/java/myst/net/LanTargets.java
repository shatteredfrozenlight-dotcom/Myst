package myst.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.List;

/** Broadcast addresses of the active non-loopback IPv4 interfaces, plus the limited broadcast. */
public final class LanTargets {
    private LanTargets() {}

    public static List<InetSocketAddress> broadcast(int port) {
        List<InetSocketAddress> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses())
                    if (ia.getBroadcast() != null) out.add(new InetSocketAddress(ia.getBroadcast(), port));
            }
        } catch (Exception ignored) { }
        try { out.add(new InetSocketAddress(InetAddress.getByName("255.255.255.255"), port)); } catch (Exception ignored) { }
        return out;
    }
}
