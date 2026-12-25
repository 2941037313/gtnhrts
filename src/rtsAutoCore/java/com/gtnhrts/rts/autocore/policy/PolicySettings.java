package com.gtnhrts.rts.autocore.policy;

/** Per-dimension switches. Remote access defaults off; legacy machine mode defaults LINKED. */
public record PolicySettings(
        int dimension,
        boolean allowAe2Wireless,
        boolean allowLpRequestTable,
        String legacyMachineMode) {
    public static final String DEFAULT_LEGACY_MACHINE_MODE = "LINKED";

    public PolicySettings {
        PolicyRules.requireDimension(dimension);
        if (legacyMachineMode == null || !legacyMachineMode.matches("LINKED|UNLINKED")) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
    }

    public static PolicySettings defaults(int dimension) {
        return new PolicySettings(dimension, false, false, DEFAULT_LEGACY_MACHINE_MODE);
    }
}
