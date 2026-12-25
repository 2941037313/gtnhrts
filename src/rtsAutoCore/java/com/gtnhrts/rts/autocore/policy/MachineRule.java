package com.gtnhrts.rts.autocore.policy;

public record MachineRule(String machineKey, int dimension, ListMode listMode) {
    public MachineRule {
        PolicyRules.requireKey(machineKey);
        PolicyRules.requireDimension(dimension);
        if (listMode == null) throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
    }
}
