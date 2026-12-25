package com.gtnhrts.rts.architect.projection;

/** Immutable renderer policy; non-positive cell/face/cache limits fall back to the frozen defaults. */
public record ProjectionRenderConfig(int maxCellsPerFrame, int maxFacesPerFrame, int maxRangeBlocks,
        int cacheEntries, int maxCachedCells, boolean renderMatched, boolean renderOutOfRange) {
    public static final int DEFAULT_CELLS = 2048;
    public static final int DEFAULT_FACES = 8192;
    public static final int DEFAULT_CACHE_ENTRIES = 4;
    public static final int DEFAULT_CACHE_CELLS = 65536;
    public static ProjectionRenderConfig defaults() {
        return new ProjectionRenderConfig(DEFAULT_CELLS, DEFAULT_FACES, -1, DEFAULT_CACHE_ENTRIES,
                DEFAULT_CACHE_CELLS, false, false);
    }
    public int effectiveCellsPerFrame() { return maxCellsPerFrame > 0 ? maxCellsPerFrame : DEFAULT_CELLS; }
    public int effectiveFacesPerFrame() { return maxFacesPerFrame > 0 ? maxFacesPerFrame : DEFAULT_FACES; }
    public int effectiveCacheEntries() { return cacheEntries > 0 ? cacheEntries : DEFAULT_CACHE_ENTRIES; }
    public int effectiveCachedCells() { return maxCachedCells > 0 ? maxCachedCells : DEFAULT_CACHE_CELLS; }
    /** Stable hash of every policy field (no identity/time/random input). */
    public int configHash() {
        int h = maxCellsPerFrame;
        h = 31 * h + maxFacesPerFrame;
        h = 31 * h + maxRangeBlocks;
        h = 31 * h + cacheEntries;
        h = 31 * h + maxCachedCells;
        h = 31 * h + (renderMatched ? 1 : 0);
        h = 31 * h + (renderOutOfRange ? 1 : 0);
        return h;
    }
}
