package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Observed work/container state for one cell. UNKNOWN is never idle/empty. */
public record WorkFacts(GridPos target, WorkState state, long observedRevision, String source) {
    public enum WorkState { IDLE_EMPTY, RUNNING, HAS_CONTENTS, HAS_ENERGY, ACTIVE_PROCESS, UNKNOWN }
    public WorkFacts {
        Objects.requireNonNull(target); Objects.requireNonNull(state); Objects.requireNonNull(source);
        if (observedRevision < 0) throw new IllegalArgumentException("observedRevision must be >= 0");
    }
}
