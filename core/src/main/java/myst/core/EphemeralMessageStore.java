package myst.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Memory-only chat store. Never touches disk.
 *  - Hard maximum lifetime {@link #MAX_LIFETIME_MS} (15 min), not configurable.
 *  - A message is deleted {@link #READ_GRACE_MS} (30 s) after it is first marked read (or at the hard cap, whichever is first).
 *  - {@link #wipe()} clears everything (panic wipe).
 */
public final class EphemeralMessageStore {
    public static final long MAX_LIFETIME_MS = 15 * 60 * 1000L;

    public static final long READ_GRACE_MS = 30 * 1000L;

    public static final class Message {
        public final String id, from, text;
        public final long receivedAtMs;
        volatile long readAtMs = -1;
        Message(String id, String from, String text, long receivedAtMs) { this.id = id; this.from = from; this.text = text; this.receivedAtMs = receivedAtMs; }
    }

    private final LongSupplier clock;
    private final Map<String, Message> messages = new LinkedHashMap<>();

    public EphemeralMessageStore(LongSupplier clockMs) { this.clock = clockMs; }

    public synchronized void add(String id, String from, String text) {
        sweep();
        messages.putIfAbsent(id, new Message(id, from, text, clock.getAsLong()));
    }

    /** Current messages, oldest first. Expired ones are dropped first. */
    public synchronized List<Message> snapshot() { sweep(); return new ArrayList<>(messages.values()); }

    /** Mark read: starts a 30 s countdown, after which the message is deleted. Marking again does not extend it. */
    public synchronized void markRead(String id) {
        Message m = messages.get(id);
        if (m != null && m.readAtMs < 0) m.readAtMs = clock.getAsLong();
    }

    public synchronized void markAllRead() { for (String id : new ArrayList<>(messages.keySet())) markRead(id); }

    /** Milliseconds until this read message disappears, or -1 if unread / unknown. */
    public synchronized long msUntilDeleted(String id) {
        sweep();
        Message m = messages.get(id);
        return m == null || m.readAtMs < 0 ? -1 : Math.max(0, m.readAtMs + READ_GRACE_MS - clock.getAsLong());
    }

    /** Drop everything older than the hard cap. Call on a timer too, not only on access. */
    public synchronized void sweep() {
        long now = clock.getAsLong(), cutoff = now - MAX_LIFETIME_MS;
        Iterator<Message> it = messages.values().iterator();
        while (it.hasNext()) {
            Message m = it.next();
            if (m.receivedAtMs <= cutoff || (m.readAtMs >= 0 && m.readAtMs + READ_GRACE_MS <= now)) it.remove();
        }
    }

    public synchronized void wipe() { messages.clear(); }

    public synchronized int size() { sweep(); return messages.size(); }
}
