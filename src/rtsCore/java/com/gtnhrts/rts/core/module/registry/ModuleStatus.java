package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import java.util.List;
import java.util.Objects;

/** Immutable read model for status, health and management surfaces. It never exposes a module instance. */
public record ModuleStatus(
        ModuleId id,
        String version,
        ModuleState state,
        String reasonCode,
        String messageKey,
        List<String> missing,
        boolean restartRequired,
        long revision) {

    public ModuleStatus {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(state, "state");
        missing = List.copyOf(Objects.requireNonNull(missing, "missing"));
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
    }
}
