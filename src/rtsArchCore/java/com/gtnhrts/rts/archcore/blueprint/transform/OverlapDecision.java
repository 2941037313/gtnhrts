package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.List;
import java.util.Objects;

/** Evidence for a world cell reached by more than one copy (same expected or conflict/override). */
public record OverlapDecision(GridPos worldPos, List<Integer> copyIndices, boolean sameExpected,
        boolean allowed, int representativeCopyIndex, String code, Severity severity, String detail) {
    public OverlapDecision {
        Objects.requireNonNull(worldPos); copyIndices = List.copyOf(copyIndices); Objects.requireNonNull(detail); Objects.requireNonNull(severity);
    }
}
