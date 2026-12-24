package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import java.util.Objects;

public record ModuleHealthChange(ModuleId id, ModuleHealthLevel previousLevel, ModuleHealthLevel currentLevel,
        ModuleState previousState, ModuleState currentState, String reasonCode, long tick, long revision) {
    public ModuleHealthChange {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(previousLevel, "previousLevel");
        Objects.requireNonNull(currentLevel, "currentLevel");
        Objects.requireNonNull(previousState, "previousState");
        Objects.requireNonNull(currentState, "currentState");
        Objects.requireNonNull(reasonCode, "reasonCode");
    }
}
