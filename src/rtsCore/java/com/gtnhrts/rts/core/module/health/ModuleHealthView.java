package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record ModuleHealthView(long revision, List<ModuleHealth> modules) {
    public ModuleHealthView {
        if (revision < 0) throw new IllegalArgumentException("negative revision");
        modules = List.copyOf(Objects.requireNonNull(modules, "modules"));
    }
    public Optional<ModuleHealth> find(ModuleId id) {
        return modules.stream().filter(m -> m.id().equals(id)).findFirst();
    }
}
