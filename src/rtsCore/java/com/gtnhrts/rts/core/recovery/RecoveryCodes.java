package com.gtnhrts.rts.core.recovery;

/** Existing C01/C02 codes; P022 adds no new error codes. */
public final class RecoveryCodes {
    public static final String INCONSISTENT = "RTS-CORE-012";
    public static final String PERSISTENCE = "RTS-CORE-016";
    public static final String UNCERTAIN = "RTS-CORE-009";
    public static final String KIND_UNREGISTERED = "RTS-CORE-017";
    public static final String REPLAY_FORBIDDEN = "RTS-CORE-010";
    public static final String NOT_FOUND = "RTS-CORE-002";
    public static final String RESOURCE_OBSERVATION = "RTS-RES-015";
    public static final String RESOURCE_REBUILD = "RTS-RES-017";
    private RecoveryCodes() { }
}
