package com.gtnhrts.rts.autocore.plan.core;

/** P059/P060 seam for probability, fuel, tool and fluid-stage rules. */
@FunctionalInterface
public interface StagePass {

    StagePassResult apply(StagePassRequest request);
}
