package com.gtnhrts.rts.core.replay;

import java.util.Objects;

public record FaultSpec(long atTick, FaultKind kind, String target, int count) {
    public FaultSpec {
        Objects.requireNonNull(kind, "kind"); Objects.requireNonNull(target, "target");
        if (atTick < 0 || count <= 0 || target.isBlank()) throw new IllegalArgumentException("invalid fault spec");
    }
}
