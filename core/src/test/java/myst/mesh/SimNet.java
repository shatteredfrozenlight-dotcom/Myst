package myst.mesh;

import java.util.*;
import myst.core.Transport;
import myst.core.TransportCaps;

/** Deterministic discrete-event network simulator with virtual time, per-hop latency and random loss. */
final class SimNet {
    private static final class Ev implements Comparable<Ev> {
        final long at; final long order; final Runnable r;
        Ev(long at, long order, Runnable r) { this.at = at; this.order = order; this.r = r; }
        public int compareTo(Ev o) { return at != o.at ? Long.compare(at, o.at) : Long.compare(order, o.order); }
    }

    long now = 0;
    private long counter = 0;
    private final PriorityQueue<Ev> q = new PriorityQueue<>();
    final Random rng;
    double loss = 0;
    long hopLatencyMs = 20;
    int transmissions = 0;
    final List<Node> nodes = new ArrayList<>();
    final Set<String> cut = new HashSet<>();

    final long seed;
    SimNet(long seed) { this.seed = seed; rng = new Random(seed); }

    void schedule(long delay, Runnable r) { q.add(new Ev(now + delay, counter++, r)); }

    void runUntilIdle() {
        int guard = 0;
        while (!q.isEmpty() && guard++ < 5_000_000) { Ev e = q.poll(); now = e.at; e.r.run(); }
    }

    void runFor(long ms) {
        long end = now + ms; int guard = 0;
        while (!q.isEmpty() && q.peek().at <= end && guard++ < 5_000_000) { Ev e = q.poll(); now = e.at; e.r.run(); }
        now = end;
    }

    Node addNode(String name) { Node n = new Node(name); nodes.add(n); return n; }

    void link(Node a, Node b) { a.neighbours.add(b); b.neighbours.add(a); }
    void unlink(Node a, Node b) { a.neighbours.remove(b); b.neighbours.remove(a); }

    final class Node implements Transport {
        final String name;
        final List<Node> neighbours = new ArrayList<>();
        Receiver receiver;
        MeshRouter router;
        final List<byte[]> receivedChat = new ArrayList<>(), receivedVoice = new ArrayList<>();
        final List<Long> chatAt = new ArrayList<>();
        boolean up = true;

        Node(String name) { this.name = name; }

        void start() {
            router = new MeshRouter(Collections.<Transport>singletonList(this), () -> now, SimNet.this::schedule, new Random(name.hashCode() * 31L + seed),
                (type, payload, from) -> { (type == MeshRouter.TYPE_CHAT ? receivedChat : receivedVoice).add(payload); if (type == MeshRouter.TYPE_CHAT) chatAt.add(now); });
        }

        public TransportCaps caps() { return new TransportCaps("sim", TransportCaps.Delivery.DATAGRAM, 4096, 1000, false); }
        public boolean isUp() { return up; }
        public Set<String> peers() { Set<String> s = new LinkedHashSet<>(); for (Node n : neighbours) s.add(n.name); return s; }
        public void setReceiver(Receiver r) { receiver = r; }
        public boolean send(byte[] frame, String to) {
            for (Node n : neighbours) {
                if (!n.name.equals(to)) continue;
                transmissions++;
                if (loss > 0 && rng.nextDouble() < loss) return true;
                final Node dst = n; final byte[] copy = frame.clone();
                schedule(hopLatencyMs, () -> { if (dst.up && dst.receiver != null) dst.receiver.onFrame(name, copy); });
                return true;
            }
            return false;
        }
    }
}
