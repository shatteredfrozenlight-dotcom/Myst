package myst.voice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * Reorders the packets of ONE voice burst for playback and gives up on lost ones instead of stalling.
 *  - Holds the first audio until {@code prebuffer} packets are buffered, or {@code prebufferWaitMs} has passed.
 *  - Then releases packets strictly in order as they become contiguous.
 *  - If the next packet is missing, waits up to {@code gapTimeoutMs}, then skips it (counted in {@link #lost}).
 *  - Packets that arrive after their slot has passed, duplicates, and anything beyond {@code maxPackets} are dropped.
 * Control packets (START repeats) occupy a sequence number too: push them with {@code null} frames.
 * Memory only. Not thread-safe.
 */
public final class JitterBuffer {
    private final LongSupplier clock;
    private final int prebuffer, maxPackets;
    private final long gapTimeoutMs, prebufferWaitMs;
    private final TreeMap<Integer, List<byte[]>> held = new TreeMap<>();
    private long firstArrivalMs = -1, gapSinceMs = -1;
    private int next = 0;            // next sequence number to release (valid once started)
    private boolean started = false;
    private int endSeq = -1;         // last sequence number of the burst, once END is known

    public int lost, late, duplicates, overflow;

    public JitterBuffer(LongSupplier clockMs, int prebuffer, long prebufferWaitMs, long gapTimeoutMs, int maxPackets) {
        this.clock = clockMs; this.prebuffer = prebuffer; this.prebufferWaitMs = prebufferWaitMs;
        this.gapTimeoutMs = gapTimeoutMs; this.maxPackets = maxPackets;
    }

    /** Returns false if the packet was dropped (late, duplicate, or buffer full). */
    public boolean push(int seq, List<byte[]> frames) {
        if (firstArrivalMs < 0) firstArrivalMs = clock.getAsLong();
        if (started && seq < next) { late++; return false; }
        if (held.containsKey(seq)) { duplicates++; return false; }
        if (held.size() >= maxPackets) { overflow++; return false; }
        held.put(seq, frames == null ? Collections.<byte[]>emptyList() : frames);
        return true;
    }

    /** The burst's last sequence number (from the END packet). */
    public void markEnd(int lastSeq) { endSeq = lastSeq; }

    /** Returns the audio frames that are ready now, in order (flattened). */
    public List<byte[]> drain() {
        List<byte[]> out = new ArrayList<>();
        if (held.isEmpty()) return out;
        long now = clock.getAsLong();
        if (!started) {
            if (held.size() < prebuffer && now - firstArrivalMs < prebufferWaitMs && endSeq < 0) return out;
            started = true;
            next = held.firstKey(); // anything before the earliest packet we heard is unknowable
        }
        while (true) {
            List<byte[]> p = held.remove(next);
            if (p != null) { out.addAll(p); next++; gapSinceMs = -1; continue; }
            if (held.isEmpty()) break;
            // The next packet is missing but later ones are held: wait a little, then skip the hole.
            if (gapSinceMs < 0) gapSinceMs = now;
            if (now - gapSinceMs < gapTimeoutMs) break;
            int skipTo = held.firstKey();
            lost += skipTo - next; next = skipTo; gapSinceMs = -1;
        }
        return out;
    }

    /** True once END was seen and everything up to it has been released or given up on. */
    public boolean finished() { return endSeq >= 0 && started && next > endSeq; }
}
