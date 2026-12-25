package com.gtnhrts.rts.architect.projection;

/** Read-only render counters; planner returns this call's deltas, service returns cumulative counters. */
public record ProjectionRenderStats(long frames, int lastCells, int lastFaces, int skippedCulled,
        int skippedHiddenFace, int cacheHits, int cacheMisses, boolean budgetExhausted, boolean stale, boolean hidden) {
    public ProjectionRenderStats {
        if (frames < 0 || lastCells < 0 || lastFaces < 0 || skippedCulled < 0 || skippedHiddenFace < 0
                || cacheHits < 0 || cacheMisses < 0)
            throw new IllegalArgumentException("negative render stats");
    }
    public static ProjectionRenderStats initial() {
        return new ProjectionRenderStats(0, 0, 0, 0, 0, 0, 0, false, false, false);
    }
}
