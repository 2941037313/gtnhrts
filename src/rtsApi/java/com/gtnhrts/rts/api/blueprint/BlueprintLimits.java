package com.gtnhrts.rts.api.blueprint;

/**
 * Blueprint decode/encode resource limits. Each limit is non-negative; exceeding a limit is
 * reported as {@code RTS-BLD-007} instead of truncating content. The frozen constants are the
 * standard R2 limits.
 */
public record BlueprintLimits(int maxBytes, int maxCells, int maxDimension, int maxNbtDepth) {

    /** Current R2 JSON blueprint format version. */
    public static final int R2_BLUEPRINT_FORMAT_VERSION = 1;
    /** Standard raw blueprint payload limit (16 MiB). */
    public static final int MAX_BLUEPRINT_BYTES = 16777216;
    /** Standard maximum number of blueprint cells. */
    public static final int MAX_CELLS = 262144;
    /** Standard maximum extent of any blueprint axis. */
    public static final int MAX_DIM = 512;
    /** Standard maximum NBT nesting depth. */
    public static final int MAX_NBT_DEPTH = 32;

    public BlueprintLimits {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be >= 0");
        }
        if (maxCells < 0) {
            throw new IllegalArgumentException("maxCells must be >= 0");
        }
        if (maxDimension < 0) {
            throw new IllegalArgumentException("maxDimension must be >= 0");
        }
        if (maxNbtDepth < 0) {
            throw new IllegalArgumentException("maxNbtDepth must be >= 0");
        }
    }
}
