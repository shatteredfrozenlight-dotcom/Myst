package myst.core;

/** What a transport can do. Policy picks transports from this, not from their names. */
public final class TransportCaps {
    public enum Delivery { RELIABLE, DATAGRAM }
    public final String id;            // "ble", "wifi-aware", "wifi-direct", "lan"
    public final Delivery delivery;
    public final int maxPayloadBytes;
    public final int approxKbps;       // rough sustained throughput, measured in the Phase 0 spike
    public final boolean lowPower;
    public TransportCaps(String id, Delivery delivery, int maxPayloadBytes, int approxKbps, boolean lowPower) {
        this.id = id; this.delivery = delivery; this.maxPayloadBytes = maxPayloadBytes; this.approxKbps = approxKbps; this.lowPower = lowPower;
    }
}
