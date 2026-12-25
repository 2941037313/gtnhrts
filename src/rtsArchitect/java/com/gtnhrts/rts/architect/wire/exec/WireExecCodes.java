package com.gtnhrts.rts.architect.wire.exec;

/** Existing C06 RTS-BLD codes only; no new failure code is introduced by P098. */
public final class WireExecCodes {
    public static final String UNLOADED = "RTS-BLD-016";
    public static final String PROTECTION_DENY = "RTS-BLD-017";
    public static final String PROTECTION_UNKNOWN = "RTS-BLD-018";
    public static final String STALE = "RTS-BLD-019";
    public static final String NO_ROUTE = "RTS-BLD-022";
    public static final String UNSUPPORTED = "RTS-BLD-023";
    public static final String INVALID = "RTS-BLD-024";
    public static final String CROSS = "RTS-BLD-025";
    public static final String LOAD_UNVERIFIED = "RTS-BLD-026";
    public static final String BLOCKED = "RTS-BLD-032";
    public static final String SHORTAGE = "RTS-BLD-033";
    public static final String RETRIES_EXHAUSTED = "RTS-BLD-034";
    public static final String NEED_SHARED_CHANGE = "BLOCKED_NEED_SHARED_CHANGE";
    private WireExecCodes() { }

    public static boolean isKnown(String code) {
        return code != null && switch (code) {
            case UNLOADED, PROTECTION_DENY, PROTECTION_UNKNOWN, STALE, NO_ROUTE, UNSUPPORTED, INVALID, CROSS,
                    BLOCKED, SHORTAGE, RETRIES_EXHAUSTED -> true;
            default -> false;
        };
    }
}
