package com.gtnhrts.rts.automation.world;

/** Hard per-call bounds for world observation. Exceeding a bound is an explicit client error, never truncation. */
public record WorldQueryPolicy(int maxRadius, int maxBlocks, int maxEntities, int maxTiles) {

    public WorldQueryPolicy {
        if (maxRadius <= 0 || maxBlocks <= 0 || maxEntities <= 0 || maxTiles <= 0) {
            throw new IllegalArgumentException("world query policy limits must all be > 0");
        }
    }

    public static WorldQueryPolicy standard() {
        return new WorldQueryPolicy(16, 40000, 512, 1024);
    }
}
