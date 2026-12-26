package com.gtnhrts.rts.archcore.build.plan;

/** Boundary that opened a stage: dependency layer, region change, or phase/capacity change. */
public enum StageKind {
    DEPENDENCY,
    REGION,
    PHASE
}
