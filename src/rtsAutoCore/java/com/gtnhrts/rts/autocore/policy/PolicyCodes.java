package com.gtnhrts.rts.autocore.policy;

/** Stable policy diagnostic codes and message keys; no exception text is ever used as a key. */
public final class PolicyCodes {
    public static final String INVALID_PARAMETER = "RTS-POL-001";
    public static final String INVALID_OR_DUPLICATE_RULE = "RTS-POL-002";
    public static final String READ_ONLY_OR_CORRUPT = "RTS-POL-003";
    public static final String REVISION_MISMATCH_OR_SAVE_FAILED = "RTS-POL-004";
    public static final String NOT_AUTHORIZED = "RTS-POL-006";
    public static final String CONFLICT = "RTS-POL-007";
    public static final String UNKNOWN = "RTS-POL-008";
    public static final String UNMAPPED_LEGACY = "RTS-POL-009";
    public static final String DENIED_BY_SCOPE = "RTS-POL-010";
    public static final String DATA_TOO_NEW = "RTS-DATA-002";
    public static final String DENIED_MESSAGE_KEY = "rts.automation.policy.denied";
    public static final String UNKNOWN_MESSAGE_KEY = "rts.automation.policy.unknown";
    public static final String CONFLICT_MESSAGE_KEY = "rts.automation.policy.conflict";
    public static final String READ_ONLY_MESSAGE_KEY = "rts.automation.policy.readOnly";
    public static final String WRITE_BLOCKED_MESSAGE_KEY = "rts.automation.policy.writeBlocked";
    public static final String PERMISSION_DENIED_MESSAGE_KEY = "rts.automation.policy.permissionDenied";
    public static final String INVALID_RULE_MESSAGE_KEY = "rts.automation.policy.invalidRule";
    public static final String UNMAPPED_LEGACY_MESSAGE_KEY = "rts.automation.policy.unmappedLegacy";
    public static final String PASSIVE_PROTECTED_MESSAGE_KEY = "rts.automation.policy.passiveProtected";

    private PolicyCodes() {
    }
}
