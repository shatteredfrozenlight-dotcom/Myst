package myst.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Decides which radios are switched on. Tiers are listed best-first, e.g. [LAN, Wi-Fi Aware/Direct, Bluetooth].
 *  - Tier 0 (LAN) is always on.
 *  - A tier is switched on after every tier before it has had no peers for its {@code graceMs}.
 *  - A tier is switched off again once it has had no peers of its own while an earlier tier has had peers
 *    for {@code holdMs}, unless it is marked {@code alwaysOn}.
 * It only starts and stops transports; the mesh router floods over every transport that is up, so a phone with
 * LAN and Bluetooth neighbours bridges between them. Call {@link #tick()} every second or so from one thread.
 */
public final class TransportSupervisor {
    /** A radio that can be started and stopped. {@code transport().isUp()} must be false while stopped. */
    public interface Tier {
        Transport transport();
        void start();
        void stop();
        String label();
    }

    public static final class Config {
        public final long graceMs, holdMs; public final boolean alwaysOn;
        public Config(long graceMs, long holdMs, boolean alwaysOn) { this.graceMs = graceMs; this.holdMs = holdMs; this.alwaysOn = alwaysOn; }
    }

    private final List<Tier> tiers = new ArrayList<>();
    private final List<Config> cfg = new ArrayList<>();
    private final long[] lonelySince, hasPeersSince;
    private final boolean[] on;
    private final LongSupplier clock;

    public TransportSupervisor(List<Tier> tiers, List<Config> configs, LongSupplier clockMs) {
        if (tiers.isEmpty() || tiers.size() != configs.size()) throw new IllegalArgumentException();
        this.tiers.addAll(tiers); this.cfg.addAll(configs); this.clock = clockMs;
        int n = tiers.size();
        lonelySince = new long[n]; hasPeersSince = new long[n]; on = new boolean[n];
        java.util.Arrays.fill(lonelySince, -1); java.util.Arrays.fill(hasPeersSince, -1);
    }

    public synchronized void tick() {
        long now = clock.getAsLong();
        int n = tiers.size();
        boolean[] peers = new boolean[n];
        for (int i = 0; i < n; i++) {
            peers[i] = on[i] && tiers.get(i).transport().isUp() && !tiers.get(i).transport().peers().isEmpty();
            if (on[i]) {
                if (peers[i]) { hasPeersSince[i] = hasPeersSince[i] < 0 ? now : hasPeersSince[i]; lonelySince[i] = -1; }
                else { lonelySince[i] = lonelySince[i] < 0 ? now : lonelySince[i]; hasPeersSince[i] = -1; }
            }
        }
        if (!on[0]) { tiers.get(0).start(); on[0] = true; lonelySince[0] = now; }
        for (int k = 1; k < n; k++) {
            if (!on[k]) {
                // every earlier tier must be on and have been lonely for this tier's grace period
                boolean allLonely = true;
                for (int j = 0; j < k; j++) if (!on[j] || peers[j] || lonelySince[j] < 0 || now - lonelySince[j] < cfg.get(k).graceMs) { allLonely = false; break; }
                if (allLonely || cfg.get(k).alwaysOn) { tiers.get(k).start(); on[k] = true; lonelySince[k] = now; hasPeersSince[k] = -1; }
            } else if (!cfg.get(k).alwaysOn && !peers[k] && lonelySince[k] >= 0 && now - lonelySince[k] >= cfg.get(k).holdMs) {
                boolean earlierWorking = false;
                for (int j = 0; j < k; j++) if (peers[j] && hasPeersSince[j] >= 0 && now - hasPeersSince[j] >= cfg.get(k).holdMs) earlierWorking = true;
                if (earlierWorking) { tiers.get(k).stop(); on[k] = false; lonelySince[k] = -1; hasPeersSince[k] = -1; }
            }
        }
    }

    /** Labels of the radios currently on, best first, for the UI ("LAN", "LAN + Bluetooth"). */
    public synchronized List<String> active() {
        List<String> r = new ArrayList<>();
        for (int i = 0; i < on.length; i++) if (on[i]) r.add(tiers.get(i).label());
        return r;
    }

    public synchronized void stopAll() {
        for (int i = 0; i < on.length; i++) if (on[i]) { tiers.get(i).stop(); on[i] = false; }
        java.util.Arrays.fill(lonelySince, -1); java.util.Arrays.fill(hasPeersSince, -1);
    }
}
