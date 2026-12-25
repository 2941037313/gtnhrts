package com.gtnhrts.rts.archcore.structure;

/** Reused C06 RTS-BLD codes and P084-only RTS-STR codes; no new API error codes. */
public final class StructureCodes {
    public static final String TEMPLATE_INVALID = "RTS-STR-001";
    public static final String POSE_INVALID = "RTS-STR-002";
    public static final String FAMILY_UNSUPPORTED = "RTS-STR-003";
    public static final String ANCHOR_INVALID = "RTS-BLD-001";
    public static final String TRANSFORM_UNSUPPORTED = "RTS-BLD-002";
    public static final String MIRROR_FORBIDDEN = "RTS-BLD-003";
    public static final String BOUNDS_INVALID = "RTS-BLD-006";
    public static final String MISSING = "RTS-BLD-012";
    public static final String MISMATCH = "RTS-BLD-013";
    public static final String UNREADABLE = "RTS-BLD-014";
    public static final String UNLOADED = "RTS-BLD-016";
    private StructureCodes() { }
}
