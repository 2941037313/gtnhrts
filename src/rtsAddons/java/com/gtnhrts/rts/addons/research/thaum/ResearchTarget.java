package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Exact REQUIRED positions observed on this paper; an empty target is already complete. */
public record ResearchTarget(Set<ResearchPos> requiredPositions) {
    public ResearchTarget {
        Objects.requireNonNull(requiredPositions, "requiredPositions");
        List<ResearchPos> ordered = new ArrayList<>(new LinkedHashSet<>(requiredPositions));
        if (ordered.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("required positions must not contain null");
        Collections.sort(ordered);
        requiredPositions = Collections.unmodifiableSet(new LinkedHashSet<>(ordered));
    }
}
