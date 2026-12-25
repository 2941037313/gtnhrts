package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.StationId;

/** One execution shard proposed by P058; the default planner emits exactly one shard. */
public record BatchShard(int index, int batches, StationId preferredStation, int toolUses) {

    public BatchShard {
        if (index < 0 || batches <= 0 || toolUses < 0) {
            throw new IllegalArgumentException("shard index/batches/toolUses invalid");
        }
    }
}
