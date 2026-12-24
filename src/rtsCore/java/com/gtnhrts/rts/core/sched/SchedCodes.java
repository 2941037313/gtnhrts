package com.gtnhrts.rts.core.sched;

/** Existing C01 result codes used by scheduler diagnostics; no new error codes. */
public final class SchedCodes {
    public static final String INSTRUCTION_PENDING = "RTS-CORE-006";
    public static final String RESULT_MISMATCH = "RTS-CORE-007";
    public static final String UNCERTAIN = "RTS-CORE-009";
    public static final String DUPLICATE_INSTRUCTION = "RTS-CORE-010";
    public static final String NOT_AUTO = "RTS-CORE-011";
    public static final String RECOVERY_OR_DRIVER = "RTS-CORE-012";
    public static final String INTENT_LOG = "RTS-CORE-016";
    public static final String HANDLER_REGISTRATION = "RTS-CORE-017";
    private SchedCodes() { }
}
