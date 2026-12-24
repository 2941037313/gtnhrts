package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** Directed material, tool, shared-port or batch dependency between stages. */
public record PlanEdge(int fromStage, int toStage, ResourceKey resource, int amount, EdgeKind kind) {

    public PlanEdge {
        if (fromStage < 0) {
            throw new IllegalArgumentException("fromStage must be >= 0");
        }
        if (toStage < 0) {
            throw new IllegalArgumentException("toStage must be >= 0");
        }
        Objects.requireNonNull(resource, "resource");
        if (amount <= 0) {
            throw new IllegalArgumentException("edge amount must be > 0");
        }
        Objects.requireNonNull(kind, "kind");
    }
}
