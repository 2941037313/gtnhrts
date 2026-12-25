package com.gtnhrts.rts.addons.devtools;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;

/** Deterministic explicit-session fault budget; never opens network or damages a real world/file. */
public final class FaultInjector {
    private final Map<FaultSpec, Integer> used = new LinkedHashMap<>();
    private final List<FaultSpec> specs;
    public FaultInjector(List<FaultSpec> specs) { this.specs = List.copyOf(Objects.requireNonNull(specs, "specs")); }
    public synchronized Optional<FaultKind> take(long tick, String target) {
        for (FaultSpec s : specs) {
            int n = used.getOrDefault(s, 0);
            if (n >= s.count() || s.atTick() != tick) continue;
            if (!s.target().equals("*") && !s.target().equals(target)) continue;
            used.put(s, n + 1); return Optional.of(s.kind());
        }
        return Optional.empty();
    }
    public synchronized int remaining(FaultSpec spec) { return Math.max(0, spec.count() - used.getOrDefault(spec, 0)); }
    public List<FaultSpec> specs() { return specs; }
}
