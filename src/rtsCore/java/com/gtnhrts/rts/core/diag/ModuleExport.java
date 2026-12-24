package com.gtnhrts.rts.core.diag;

import com.gtnhrts.rts.api.module.ModuleState;
import java.util.List;
import java.util.Objects;

public record ModuleExport(String moduleId, String version, ModuleState state, String reasonCode,
        List<String> missing) {
    public ModuleExport {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(state, "state");
        missing = List.copyOf(Objects.requireNonNull(missing, "missing"));
    }
}
