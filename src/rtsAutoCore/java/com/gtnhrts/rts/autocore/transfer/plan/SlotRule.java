package com.gtnhrts.rts.autocore.transfer.plan;

import com.gtnhrts.rts.api.resource.ResourceKind;

/** Explicit metadata for one physical slot; missing metadata is never guessed by the planner. */
public record SlotRule(int index, ResourceKind kind, int capacity, boolean canInsert, boolean canExtract) {
    public SlotRule {
        if (index < 0) throw new IllegalArgumentException("index must be >= 0");
        if (kind == null) throw new IllegalArgumentException("kind");
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be > 0");
    }
}
