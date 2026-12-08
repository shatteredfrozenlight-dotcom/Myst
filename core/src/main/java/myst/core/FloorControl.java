package myst.core;

import java.util.function.LongSupplier;

/**
 * Half-duplex floor control: one speaker at a time, like a real radio.
 * The floor is held by whoever's packets were heard within {@link #STALE_MS}; a silent holder times out.
 */
public final class FloorControl {
    public static final long STALE_MS = 1_500L;

    public enum Kind { IDLE, RECEIVING, TRANSMITTING }

    public static final class State {
        public final Kind kind;
        public final String speaker; // only when RECEIVING
        State(Kind kind, String speaker) { this.kind = kind; this.speaker = speaker; }
    }

    private final LongSupplier clock;
    private boolean transmitting = false;
    private String speaker = null;
    private long lastHeardMs = 0L;

    public FloorControl(LongSupplier clockMs) { this.clock = clockMs; }

    public synchronized State state() {
        expire();
        if (transmitting) return new State(Kind.TRANSMITTING, null);
        if (speaker != null) return new State(Kind.RECEIVING, speaker);
        return new State(Kind.IDLE, null);
    }

    /** A voice packet arrived from [from]. First speaker wins; others are ignored until the floor frees. */
    public synchronized boolean onPacketHeard(String from) {
        expire();
        if (transmitting) return false;
        if (speaker == null || speaker.equals(from)) { speaker = from; lastHeardMs = clock.getAsLong(); return true; }
        return false;
    }

    public synchronized void onBurstEnded(String from) { if (from.equals(speaker)) speaker = null; }

    /** User pressed Talk. Denied if someone else currently holds the floor. */
    public synchronized boolean requestTransmit() {
        expire();
        if (speaker != null) return false;
        transmitting = true;
        return true;
    }

    public synchronized void releaseTransmit() { transmitting = false; }

    private void expire() {
        if (speaker != null && clock.getAsLong() - lastHeardMs > STALE_MS) speaker = null;
    }
}
