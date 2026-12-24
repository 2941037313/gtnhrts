package com.gtnhrts.rts.core.async;

/** Stable background-task result codes; runtime codes are reused from P012. */
public final class AsyncCodes {

    public static final String QUEUE_FULL = "RTS-ASYNC-001";
    public static final String CANCELLED = "RTS-ASYNC-002";
    public static final String APPLY_FAILED = "RTS-ASYNC-003";
    public static final String SUPERSEDED = "RTS-ASYNC-004";

    private AsyncCodes() {
    }
}
