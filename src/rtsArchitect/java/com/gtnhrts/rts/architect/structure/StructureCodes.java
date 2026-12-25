package com.gtnhrts.rts.architect.structure;

/** Runtime codes reuse C06; RTS-STR-010..013 are P085 field-only diagnostics. */
public final class StructureCodes {
    public static final String BOUNDS_INVALID = "RTS-BLD-006";
    public static final String STALE = "RTS-BLD-035";
    public static final String MISSING = "RTS-BLD-012";
    public static final String MISMATCH = "RTS-BLD-013";
    public static final String UNREADABLE = "RTS-BLD-014";
    public static final String CROSS_DIMENSION = "RTS-BLD-015";
    public static final String UNLOADED = "RTS-BLD-016";
    public static final String MAINTENANCE_DUE = "RTS-STR-010";
    public static final String MAINTENANCE_UNKNOWN = "RTS-STR-011";
    public static final String CONTROLLER_VERSION_UNSUPPORTED = "RTS-STR-012";
    public static final String TEMPLATE_BINDING_MISSING = "RTS-STR-013";
    private StructureCodes() { }
}
