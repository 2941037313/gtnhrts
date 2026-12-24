package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * One planned demolition target with the exact expected identity and the human-readable reason it
 * was selected. A stale or replaced identity must not be removed ({@code RTS-BLD-019}).
 */
public record DemolitionTarget(GridPos pos, BlockIdentity expected, String reason) {

    public DemolitionTarget {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(reason, "reason");
    }
}
