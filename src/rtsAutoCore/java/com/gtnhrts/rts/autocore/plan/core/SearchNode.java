package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** Stable search-stack entry; it carries values only, never world or task objects. */
public record SearchNode(String nodeKey, ResourceKey targetKey, int amount, int depth, int stageIndex) {

    public SearchNode {
        Objects.requireNonNull(nodeKey, "nodeKey");
        if (nodeKey.isEmpty()) {
            throw new IllegalArgumentException("nodeKey must not be empty");
        }
        Objects.requireNonNull(targetKey, "targetKey");
        if (amount < 0 || depth < 0 || stageIndex < 0) {
            throw new IllegalArgumentException("amount/depth/stageIndex must be >= 0");
        }
    }
}
