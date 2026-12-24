package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.core.module.registry.ModuleStatus;

/** Fast, read-only health probe; exceptions are isolated by ModuleHealthMonitor. */
public interface HealthCheck {
    String id();
    default boolean appliesTo(ModuleStatus status) { return true; }
    HealthCheckResult check(ModuleStatus status, long tick);
}
