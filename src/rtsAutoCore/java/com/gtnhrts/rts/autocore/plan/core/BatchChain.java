package com.gtnhrts.rts.autocore.plan.core;

/** Serial dependency between two execution shards; sharedPort selects SHARED_PORT edges. */
public record BatchChain(int fromShard, int toShard, boolean sharedPort) {

    public BatchChain {
        if (fromShard < 0 || toShard < 0 || fromShard >= toShard) {
            throw new IllegalArgumentException("chain shard indices must satisfy 0 <= from < to");
        }
    }
}
