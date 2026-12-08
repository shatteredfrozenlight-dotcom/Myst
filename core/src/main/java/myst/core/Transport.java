package myst.core;

import java.util.Set;

/** A way to move opaque, already-encrypted frames between nearby devices (BLE, Wi-Fi Aware, LAN...). */
public interface Transport {
    TransportCaps caps();
    boolean isUp();
    Set<String> peers();
    /** Send one frame to a peer, or broadcast to all if [to] is null. Returns true if accepted. */
    boolean send(byte[] frame, String to);
    /** Frames arrive here; the transport never interprets them. */
    void setReceiver(Receiver receiver);

    interface Receiver { void onFrame(String from, byte[] frame); }
}
