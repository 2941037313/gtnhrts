package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/**
 * Acceptance of a native guided operation based only on read-back of the world plus formation/diff.
 * {@code matched} and {@code remaining} report exactly what was observed; interruption or
 * {@code out_of_eu} never becomes a successful acceptance.
 */
public record MmAcceptance(
        FormationState state,
        List<GridPos> matched,
        List<GridPos> remaining,
        String evidence) {

    public MmAcceptance {
        Objects.requireNonNull(state, "state");
        matched = List.copyOf(Objects.requireNonNull(matched, "matched"));
        remaining = List.copyOf(Objects.requireNonNull(remaining, "remaining"));
        Objects.requireNonNull(evidence, "evidence");
    }
}
