package com.gtnhrts.rts.autocore.policy;

/** Legacy import diagnostic; stores only the key name and stable code, never values. */
public record PolicyImportIssue(String sourceKey, String code, String messageKey) {
    public PolicyImportIssue {
        if (sourceKey == null || sourceKey.isBlank() || sourceKey.length() > 160) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        }
        if (code == null || messageKey == null) throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
    }

    public static PolicyImportIssue unmapped(String key) {
        return new PolicyImportIssue(key, PolicyCodes.UNMAPPED_LEGACY, PolicyCodes.UNMAPPED_LEGACY_MESSAGE_KEY);
    }
}
