package com.gtnhrts.rts.core.runtime;

/** Stable runtime error codes (RTS-RUN-001..005). */
public final class RuntimeCodes {

    public static final String MAIN_THREAD_VIOLATION = "RTS-RUN-001";
    public static final String BUDGET_EXHAUSTED = "RTS-RUN-002";
    public static final String EXECUTOR_REJECTED = "RTS-RUN-003";
    public static final String BACKGROUND_FAILURE = "RTS-RUN-004";
    public static final String STALE_GENERATION = "RTS-RUN-005";

    private RuntimeCodes() {
    }
}
