package com.gtnhrts.rts.automation.step1.storage;

/** Stable W3 codes/message keys (all fail-closed; no success code is ever synthesised). */
public final class Step1StorageCodes {
    public static final String MODULE_ID = "automation.step1.storage";
    /** Task kinds owned by W3. */
    public static final String TASK_INVENTORY_CHECK = "step1.inventory_check";
    public static final String TASK_STORAGE_TRANSFER = "step1.storage_transfer";
    /** Command names owned by W3 (registered once by W7). */
    public static final String CMD_CHECK = "step1.storage.check";
    public static final String CMD_FETCH = "step1.storage.fetch";
    public static final String CMD_DEPOSIT = "step1.storage.deposit";

    // Reused frozen codes.
    public static final String NOT_READY = "RTS-CMD-002";
    public static final String INVALID_ARGS = "RTS-CORE-013";
    public static final String RES_UNKNOWN = "RTS-RES-003";
    public static final String RES_UNAVAILABLE = "RTS-RES-001";
    public static final String RES_INSUFFICIENT = "RTS-RES-002";
    public static final String RES_PARTIAL = "RTS-RES-012";
    public static final String RES_CAPACITY = "RTS-RES-016";
    public static final String RES_UNCERTAIN = "RTS-RES-017";
    public static final String RES_INVALID = "RTS-RES-007";
    public static final String INT_TARGET = "RTS-INT-003";
    public static final String INT_OPEN = "RTS-INT-004";
    public static final String INT_WINDOW = "RTS-INT-006";
    public static final String INT_CURSOR = "RTS-INT-010";
    public static final String INT_TAKEOVER = "RTS-INT-011";
    public static final String INT_REPLAY = "RTS-INT-018";

    public static final String MSG_OK = "rts.core.command.ok";
    public static final String MSG_NOT_READY = "rts.core.command.not_ready";
    public static final String MSG_INVALID_ARGS = "rts.core.command.invalid_args";
    public static final String MSG_FAILED = "rts.core.command.failed";
    public static final String MSG_UNKNOWN_STORAGE = "rts.step1.storage.command.unknownStorage";
    public static final String MSG_UNREACHABLE_STORAGE = "rts.step1.storage.command.unreachableStorage";
    public static final String MSG_BAD_STORAGE = "rts.step1.storage.command.badStorage";
    public static final String MSG_BAD_ITEM = "rts.step1.storage.command.badItem";
    public static final String MSG_BAD_COUNT = "rts.step1.storage.command.badCount";
    public static final String MSG_BAD_ARGS = "rts.step1.storage.command.badArgs";
    public static final String MSG_RECOVERING = "rts.step1.storage.command.recovering";
    public static final String MSG_NOT_AUTO = "rts.step1.storage.command.notAuto";

    public static final String TITLE_CHECK = "rts.step1.storage.task.title.check";
    public static final String TITLE_TRANSFER = "rts.step1.storage.task.title.transfer";
    public static final String PROGRESS_CHECK = "rts.step1.storage.progress.check";
    public static final String PROGRESS_TRANSFER = "rts.step1.storage.progress.transfer";

    public static final String REASON_WORLD_UNAVAILABLE = "rts.step1.storage.reason.worldUnavailable";
    public static final String REASON_DISCOVERY_INCOMPLETE = "rts.step1.storage.reason.discoveryIncomplete";
    public static final String REASON_PLAYER_UNAVAILABLE = "rts.step1.storage.reason.playerUnavailable";
    public static final String REASON_UNREADABLE_CONTAINER = "rts.step1.storage.reason.unreadableContainer";
    public static final String REASON_OPEN_FAILED = "rts.step1.storage.reason.openFailed";
    public static final String REASON_OPEN_TIMEOUT = "rts.step1.storage.reason.openTimeout";
    public static final String REASON_WINDOW_LOST = "rts.step1.storage.reason.windowLost";
    public static final String REASON_TAKEOVER = "rts.step1.storage.reason.takeover";
    public static final String REASON_WINDOW_UNREADABLE = "rts.step1.storage.reason.windowUnreadable";
    public static final String REASON_CLOSE_FAILED = "rts.step1.storage.reason.closeFailed";
    public static final String REASON_STOCK_UNKNOWN = "rts.step1.storage.reason.stockUnknown";
    public static final String REASON_INVALID_PARAMS = "rts.step1.storage.reason.invalidParams";
    public static final String REASON_UNKNOWN_STORAGE = "rts.step1.storage.reason.unknownStorage";
    public static final String REASON_UNREACHABLE_STORAGE = "rts.step1.storage.reason.unreachableStorage";
    public static final String REASON_INSUFFICIENT = "rts.step1.storage.reason.insufficient";
    public static final String REASON_CAPACITY = "rts.step1.storage.reason.capacity";
    public static final String REASON_VERIFY_FAILED = "rts.step1.storage.reason.verifyFailed";
    public static final String REASON_PARTIAL = "rts.step1.storage.reason.partial";
    public static final String REASON_TRANSFER_FAILED = "rts.step1.storage.reason.transferFailed";
    public static final String REASON_CANCELLED = "rts.step1.storage.reason.cancelled";
    public static final String REASON_UNCERTAIN = "rts.step1.storage.reason.uncertain";
    public static final String REASON_RECOVERED = "rts.step1.storage.reason.recovered";
    public static final String REASON_NO_SESSION = "rts.step1.storage.reason.noSession";

    private Step1StorageCodes() {
    }

    /** Maps a terminal outcome code to a compact user-facing reason key; never empty. */
    public static String reasonKeyFor(String code, String fallback) {
        if (code == null || code.isBlank()) return fallback;
        return switch (code) {
            case RES_INSUFFICIENT -> REASON_INSUFFICIENT;
            case RES_UNCERTAIN -> REASON_UNCERTAIN;
            case RES_CAPACITY -> REASON_TRANSFER_FAILED;
            case INT_TAKEOVER -> REASON_TAKEOVER;
            case INT_WINDOW -> REASON_WINDOW_LOST;
            case INT_TARGET -> REASON_UNREACHABLE_STORAGE;
            case RES_UNKNOWN -> REASON_UNKNOWN_STORAGE;
            default -> fallback;
        };
    }
}
