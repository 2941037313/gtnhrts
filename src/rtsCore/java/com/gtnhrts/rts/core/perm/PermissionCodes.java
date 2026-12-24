package com.gtnhrts.rts.core.perm;

/** Stable permission denial codes and the C01 command-denial mapping. */
public final class PermissionCodes {

    public static final String NOT_GRANTED = "RTS-PERM-001";
    public static final String UNKNOWN_SUBJECT = "RTS-PERM-002";
    public static final String CAPABILITY_NOT_DECLARED = "RTS-PERM-003";
    public static final String COMMAND_NOT_ALLOWED = "RTS-PERM-004";
    public static final String NAMESPACE_NOT_OWNED = "RTS-PERM-005";
    public static final String ORIGIN_NOT_ALLOWED = "RTS-PERM-006";
    public static final String PLAYER_SCOPE_MISMATCH = "RTS-PERM-007";
    public static final String INVALID_DECLARATION = "RTS-PERM-008";
    public static final String ADMIN_ONLY = "RTS-PERM-009";
    public static final String COMMAND_DENIED = "RTS-CORE-015";

    private PermissionCodes() {
    }

    /** Message key derived from a stable RTS-PERM-NNN reason code. */
    public static String messageKey(String reasonCode) {
        if (reasonCode == null || !reasonCode.matches("RTS-PERM-[0-9]{3}")) {
            throw new IllegalArgumentException("reasonCode must be RTS-PERM-NNN");
        }
        return "rts.core.perm.deny." + reasonCode.substring("RTS-PERM-".length());
    }
}
