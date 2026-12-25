package com.gtnhrts.rts.architect.mm.nativeplan;

/** Existing C06 codes only; reasons carry stable UI keys and never create new error codes. */
public enum MmDegradeReason {
    MM_UNAVAILABLE("RTS-BLD-027"),
    VERSION_UNSUPPORTED("RTS-BLD-027"),
    CAPABILITY_UNSUPPORTED("RTS-BLD-028"),
    ALIGNMENT_UNSUPPORTED("RTS-BLD-028"),
    SCOPE_OR_RANGE("RTS-BLD-029"),
    DIMENSION_MISMATCH("RTS-BLD-015"),
    CHUNK_UNLOADED("RTS-BLD-016"),
    PROTECTION_DENIED("RTS-BLD-017"),
    PROTECTION_UNKNOWN("RTS-BLD-018"),
    INTERRUPTED("RTS-BLD-030"),
    CONFLICT("RTS-BLD-032"),
    CONFIRMATION_REQUIRED("RTS-BLD-032"),
    GUIDE_INVALID("RTS-BLD-032"),
    PLAN_STALE("RTS-BLD-035"),
    FEATURE_NOT_OBSERVED("RTS-BLD-031"),
    DATA_FORBIDDEN("RTS-BLD-031"),
    UNKNOWN_MACHINE_TYPE("RTS-BLD-031"),
    SOURCE_IDENTITY_MISMATCH("RTS-BLD-031"),
    SMART_COPY_UNVERIFIED("RTS-BLD-031"),
    CONFIG_OR_ORIENTATION_UNVERIFIED("RTS-BLD-031"),
    READBACK_UNVERIFIED("RTS-BLD-031");
    private final String code;
    MmDegradeReason(String code) { this.code = code; }
    public String code() { return code; }
    public String messageKey() { return "rts.architect.mm.native.reason." + name().toLowerCase(java.util.Locale.ROOT); }
}
