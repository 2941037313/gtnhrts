package com.gtnhrts.rts.automation.interact.actions;

/** P046 action codes plus reused C03/C01 codes; never invents a new C03 code. */
public final class ActionCodes {
    public static final String INVALID_ARGS = "RTS-ACT-001";
    public static final String UNSUPPORTED = "RTS-ACT-002";
    public static final String TARGET_CHANGED = "RTS-ACT-003";
    public static final String TOOL_REQUIRED = "RTS-ACT-004";
    public static final String TOOL_UNSAFE = "RTS-ACT-005";
    public static final String REJECTED = "RTS-ACT-006";
    public static final String UNCONFIRMED = "RTS-ACT-007";
    public static final String WINDOW_UNUSABLE = "RTS-ACT-008";
    public static final String PROTECTION_DENIED = "RTS-ACT-010";
    public static final String TARGET_FORBIDDEN = "RTS-ACT-011";
    public static final String INT_NO_STANDING = "RTS-INT-002";
    public static final String INT_BLOCKED = "RTS-INT-003";
    public static final String INT_WINDOW = "RTS-INT-004";
    public static final String INT_SLOT = "RTS-INT-005";
    public static final String INT_STALE = "RTS-INT-007";
    public static final String INT_CURSOR = "RTS-INT-010";
    public static final String INT_YIELDED = "RTS-INT-011";
    public static final String INT_NO_PATH = "RTS-INT-012";
    public static final String INT_OWNERSHIP = "RTS-INT-014";
    public static final String INT_UNSUPPORTED_FLIGHT = "RTS-INT-016";
    public static final String INT_CANCELLED = "RTS-INT-017";
    public static final String INT_REUSED_OP = "RTS-INT-018";
    private ActionCodes() { }
}
