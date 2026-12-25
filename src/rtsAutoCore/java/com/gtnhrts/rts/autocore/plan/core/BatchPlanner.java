package com.gtnhrts.rts.autocore.plan.core;

/** P058 seam for batch count, slots, shards, tools and shared-port capacity decisions. */
@FunctionalInterface
public interface BatchPlanner {

    BatchDecision decide(BatchRequest request);
}
