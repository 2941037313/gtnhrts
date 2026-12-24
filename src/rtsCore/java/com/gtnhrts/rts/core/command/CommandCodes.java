package com.gtnhrts.rts.core.command;

/** Stable command error and message-key constants reused from C01/C07 plus P015's audit-only codes. */
public final class CommandCodes {

    public static final String RTS_CORE_013 = "RTS-CORE-013";
    public static final String RTS_CORE_014 = "RTS-CORE-014";
    public static final String RTS_CORE_015 = "RTS-CORE-015";
    public static final String RTS_CORE_016 = "RTS-CORE-016";
    public static final String RTS_CMD_001 = "RTS-CMD-001";
    public static final String RTS_CMD_002 = "RTS-CMD-002";
    public static final String RTS_CMD_003 = "RTS-CMD-003";
    public static final String RTS_MOD_010 = "RTS-MOD-010";
    public static final String RTS_RUN_001 = "RTS-RUN-001";

    public static final String MSG_USAGE = "rts.core.command.usage";
    public static final String MSG_OK = "rts.core.command.ok";
    public static final String MSG_FAILED = "rts.core.command.failed";
    public static final String MSG_UNKNOWN = "rts.core.command.unknown";
    public static final String MSG_INVALID_ARGS = "rts.core.command.invalid_args";
    public static final String MSG_DENIED = "rts.core.command.denied";
    public static final String MSG_CONFLICT = "rts.core.command.conflict";
    public static final String MSG_RECORD_FAILED = "rts.core.command.record_failed";
    public static final String MSG_RECORD_UNREADABLE = "rts.core.command.record_unreadable";
    public static final String MSG_UNKNOWN_OUTCOME = "rts.core.command.unknown_outcome";
    public static final String MSG_NOT_READY = "rts.core.command.not_ready";
    public static final String MSG_STATUS_OK = "rts.core.command.status.ok";
    public static final String MSG_STOP_ACCEPTED = "rts.core.command.stop.accepted";
    public static final String MSG_STOP_UNAVAILABLE = "rts.core.command.stop.unavailable";
    public static final String MSG_INTERNAL_ERROR = "rts.core.command.internal_error";

    private CommandCodes() {
    }
}
