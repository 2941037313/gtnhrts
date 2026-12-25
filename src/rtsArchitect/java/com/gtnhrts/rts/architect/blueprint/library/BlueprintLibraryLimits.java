package com.gtnhrts.rts.architect.blueprint.library;

/** P083 frozen library quotas and C06 per-asset ceilings (does not alter P009/P082 limits). */
public final class BlueprintLibraryLimits {
    public static final int MAX_ASSETS = 512;
    public static final long MAX_TOTAL_BYTES = 1024L * 1024L * 1024L;
    public static final int MAX_VERSIONS_PER_ASSET = 16;
    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_TAGS = 16;
    public static final int MAX_TAG_CHARS = 24;
    public static final int MAX_DESCRIPTION_CHARS = 512;
    public static final int MAX_UNDO_DEPTH = 32;
    public static final int MAX_INDEX_BYTES = 4 * 1024 * 1024;
    public static final int MAX_BLUEPRINT_BYTES = 16 * 1024 * 1024;
    public static final int MAX_CELLS = 262144;
    public static final int MAX_DIM = 512;
    private BlueprintLibraryLimits() { }
}
