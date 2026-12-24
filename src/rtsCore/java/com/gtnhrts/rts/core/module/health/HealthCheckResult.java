package com.gtnhrts.rts.core.module.health;

import java.util.List;
import java.util.Objects;

public record HealthCheckResult(ModuleHealthLevel level, String reasonCode, String messageKey,
        List<String> degradedCapabilities, List<String> evidence) {
    public HealthCheckResult {
        Objects.requireNonNull(level, "level");
        if (level != ModuleHealthLevel.HEALTHY && level != ModuleHealthLevel.DEGRADED && level != ModuleHealthLevel.FAILING) {
            throw new IllegalArgumentException("check result may only be HEALTHY/DEGRADED/FAILING");
        }
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(messageKey, "messageKey");
        if (level != ModuleHealthLevel.HEALTHY && reasonCode.trim().isEmpty()) {
            throw new IllegalArgumentException("non-healthy result requires reasonCode");
        }
        if (reasonCode.length() > 64 || messageKey.length() > 128) throw new IllegalArgumentException("diagnostic key too long");
        degradedCapabilities = List.copyOf(Objects.requireNonNull(degradedCapabilities, "degradedCapabilities"));
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
        if (degradedCapabilities.size() > 64 || evidence.size() > 64) throw new IllegalArgumentException("too many evidence fields");
    }
    public static HealthCheckResult healthy() { return new HealthCheckResult(ModuleHealthLevel.HEALTHY, "", "", List.of(), List.of()); }
    public static HealthCheckResult degraded(String reasonCode, String messageKey, List<String> capabilities, List<String> evidence) {
        return new HealthCheckResult(ModuleHealthLevel.DEGRADED, reasonCode, messageKey, capabilities, evidence);
    }
    public static HealthCheckResult failing(String reasonCode, String messageKey, List<String> evidence) {
        return new HealthCheckResult(ModuleHealthLevel.FAILING, reasonCode, messageKey, List.of(), evidence);
    }
}
