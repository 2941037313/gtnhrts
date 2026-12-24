package com.gtnhrts.rts.core.module.health;

public record HealthPolicy(int failureThreshold, int failureWindowTicks, int diagnosticCooldownTicks,
        int maxEvidence, boolean quarantineOnThreshold) {
    public HealthPolicy {
        if (failureThreshold <= 0 || failureWindowTicks <= 0 || diagnosticCooldownTicks <= 0 || maxEvidence < 1) {
            throw new IllegalArgumentException("invalid health policy");
        }
    }
    public static HealthPolicy standard() { return new HealthPolicy(3, 1200, 1200, 8, true); }
}
