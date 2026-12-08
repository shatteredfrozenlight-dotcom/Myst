package myst.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Chat prefers low-power links (BLE). Voice needs bandwidth: datagram Wi-Fi first, BLE as a degraded fallback.
 * Returns the usable transports in the order the caller should try them.
 */
public final class TransportPolicy {
    public enum Purpose { CHAT, VOICE }
    public static final int VOICE_MIN_KBPS = 24; // below this, flag the link as degraded in the UI
    private TransportPolicy() {}

    public static List<Transport> order(Purpose purpose, List<Transport> available) {
        List<Transport> up = new ArrayList<>();
        for (Transport t : available) if (t.isUp()) up.add(t);
        Comparator<Transport> byKbps = Comparator.comparingInt(t -> -t.caps().approxKbps);
        if (purpose == Purpose.CHAT) {
            up.sort(Comparator.<Transport>comparingInt(t -> t.caps().lowPower ? 0 : 1).thenComparing(byKbps));
        } else {
            up.sort(Comparator.<Transport>comparingInt(t -> t.caps().delivery == TransportCaps.Delivery.DATAGRAM ? 0 : 1).thenComparing(byKbps));
        }
        return up;
    }

    public static boolean isDegradedForVoice(Transport t) { return t.caps().approxKbps < VOICE_MIN_KBPS; }
}
