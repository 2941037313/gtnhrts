package com.gtnhrts.rts.core.action;

/** Stable C01 codes used by instruction execution; no new error codes are introduced. */
public final class ActionCodes {

    /** An instruction is already in flight or its terminal result is waiting to be persisted. */
    public static final String IN_FLIGHT = "RTS-CORE-006";
    /** A handler returned a result for another instruction or for an already closed execution. */
    public static final String RESULT_MISMATCH = "RTS-CORE-007";
    /** Timeout, handler failure, invalid result or a window lost without evidence. */
    public static final String UNCERTAIN = "RTS-CORE-009";
    /** The same instruction id was replayed or reused. */
    public static final String DUPLICATE_INSTRUCTION = "RTS-CORE-010";
    /** Reconciliation failed, produced an invalid result or found inconsistent journal evidence. */
    public static final String RECONCILE_FAILED = "RTS-CORE-012";
    /** Intent, receipt or result journal persistence or decoding failed. */
    public static final String INTENT_LOG = "RTS-CORE-016";
    /** Instruction handler kind is unregistered or was registered twice. */
    public static final String HANDLER_REGISTRATION = "RTS-CORE-017";

    private ActionCodes() {
    }
}
