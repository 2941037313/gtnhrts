package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Read-only management projection for /rts2 status and P115; commands must go through the service. */
public record ModuleManagementView(long revision, List<ModuleHealth> health, List<ModuleRetentionStatus> retention,
        Set<ModuleId> restartRequired, long observedAtTick) {
    public ModuleManagementView {
        health = List.copyOf(Objects.requireNonNull(health, "health"));
        retention = List.copyOf(Objects.requireNonNull(retention, "retention"));
        restartRequired = Set.copyOf(Objects.requireNonNull(restartRequired, "restartRequired"));
        if (revision < 0 || observedAtTick < 0) throw new IllegalArgumentException("negative view field");
    }
}
