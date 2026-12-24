package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import java.util.List;
import java.util.Objects;

public record ModuleHealth(ModuleId id, String version, ModuleState state, ModuleHealthLevel level,
        String reasonCode, String messageKey, List<String> missing, List<String> degradedCapabilities,
        List<String> evidence, long sinceTick, long checkedAtTick, long revision) {
    public ModuleHealth {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(level, "level");
        reasonCode = reasonCode == null ? "" : reasonCode;
        messageKey = messageKey == null ? "" : messageKey;
        missing = List.copyOf(Objects.requireNonNull(missing, "missing"));
        degradedCapabilities = List.copyOf(Objects.requireNonNull(degradedCapabilities, "degradedCapabilities"));
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
        if (sinceTick < 0 || checkedAtTick < 0 || revision < 0) throw new IllegalArgumentException("negative health field");
    }
}
