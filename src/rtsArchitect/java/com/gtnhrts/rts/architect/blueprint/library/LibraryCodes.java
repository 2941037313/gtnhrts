package com.gtnhrts.rts.architect.blueprint.library;

/** Frozen RTS-LIB-* codes and bilingual key names allocated to P083; storage codes are passed through. */
public final class LibraryCodes {
    public static final String NAME_INVALID = "RTS-LIB-001";
    public static final String NAME_CONFLICT = "RTS-LIB-002";
    public static final String QUOTA_EXCEEDED = "RTS-LIB-003";
    public static final String ASSET_STATE = "RTS-LIB-004";
    public static final String RECOVERY_FAILED = "RTS-LIB-005";
    public static final String REVISION_CONFLICT = "RTS-LIB-006";
    public static final String EDIT_NOT_APPLICABLE = "RTS-LIB-007";
    public static final String CONTENT_INVALID = "RTS-LIB-008";
    public static final String KEY_PREFIX = "rts.architect.blueprint.library.";
    public static final String NAME_INVALID_KEY = KEY_PREFIX + "nameInvalid";
    public static final String NAME_CONFLICT_KEY = KEY_PREFIX + "nameConflict";
    public static final String QUOTA_EXCEEDED_KEY = KEY_PREFIX + "quotaExceeded";
    public static final String ASSET_STATE_KEY = KEY_PREFIX + "assetState";
    public static final String RECOVERY_FAILED_KEY = KEY_PREFIX + "recoveryFailed";
    public static final String REVISION_CONFLICT_KEY = KEY_PREFIX + "revisionConflict";
    public static final String EDIT_NOT_APPLICABLE_KEY = KEY_PREFIX + "editNotApplicable";
    public static final String CONTENT_INVALID_KEY = KEY_PREFIX + "contentInvalid";
    public static final String DELETED_KEY = KEY_PREFIX + "deleted";
    public static final String RESTORED_KEY = KEY_PREFIX + "restored";
    public static final String PURGED_KEY = KEY_PREFIX + "purged";
    public static final String UNREADABLE_KEY = KEY_PREFIX + "unreadable";
    public static final String ORPHAN_KEY = KEY_PREFIX + "orphan";
    private LibraryCodes() { }
    public static String messageKey(String code) {
        return switch (code) {
            case NAME_INVALID -> NAME_INVALID_KEY;
            case NAME_CONFLICT -> NAME_CONFLICT_KEY;
            case QUOTA_EXCEEDED -> QUOTA_EXCEEDED_KEY;
            case ASSET_STATE -> ASSET_STATE_KEY;
            case RECOVERY_FAILED -> RECOVERY_FAILED_KEY;
            case REVISION_CONFLICT -> REVISION_CONFLICT_KEY;
            case EDIT_NOT_APPLICABLE -> EDIT_NOT_APPLICABLE_KEY;
            case CONTENT_INVALID -> CONTENT_INVALID_KEY;
            default -> code == null ? "" : code;
        };
    }
}
