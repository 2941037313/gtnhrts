package com.gtnhrts.rts.archcore.build.plan;

/** Bound for stage size and switches for deterministic region/kind splitting. */
public record StagePolicy(int maxCellsPerStage, boolean splitByRegion, boolean splitByPhase) {
    public static final int DEFAULT_MAX_CELLS = 4096;

    public StagePolicy {
        if (maxCellsPerStage <= 0) throw new IllegalArgumentException("maxCellsPerStage must be > 0");
    }

    public static StagePolicy defaults() {
        return new StagePolicy(DEFAULT_MAX_CELLS, true, true);
    }
}
