package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.*;

/** Aggregated per-target scope result; failed cells are never silently dropped. */
public record HologramScope(boolean ok, int dimension, long worldRevision, Optional<GridPos> targetMin,
        Optional<GridPos> targetMax, List<HologramScopeCheck> checks, List<String> codes) {
    public HologramScope {
        targetMin = targetMin == null ? Optional.empty() : targetMin;
        targetMax = targetMax == null ? Optional.empty() : targetMax;
        checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
    }
    public List<HologramScopeCheck> failures() { return checks.stream().filter(c -> !c.ok()).toList(); }
}
