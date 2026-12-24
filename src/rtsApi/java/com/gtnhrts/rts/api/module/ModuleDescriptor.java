package com.gtnhrts.rts.api.module;

import java.util.Objects;
import java.util.Set;

public record ModuleDescriptor(
        ModuleId id,
        String version,
        ModuleSide side,
        boolean required,
        boolean defaultEnabled,
        Set<ModuleId> requires,
        Set<String> optionalMods,
        int minApi,
        int maxApi) {

    public ModuleDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        if (version.trim().isEmpty()) {
            throw new IllegalArgumentException("version must not be empty");
        }
        Objects.requireNonNull(side, "side");
        requires = Set.copyOf(Objects.requireNonNull(requires, "requires"));
        optionalMods = Set.copyOf(Objects.requireNonNull(optionalMods, "optionalMods"));
        if (required && !"core".equals(id.value())) {
            throw new IllegalArgumentException("only the core module may be required");
        }
        if (minApi < 0 || maxApi < 0 || minApi > maxApi) {
            throw new IllegalArgumentException("API range must satisfy 0 <= minApi <= maxApi");
        }
        if (requires.contains(id)) {
            throw new IllegalArgumentException("module must not require itself");
        }
        for (String mod : optionalMods) {
            if (mod.isEmpty()) {
                throw new IllegalArgumentException("optionalMods entries must not be empty");
            }
            if (id.value().equals(mod)) {
                throw new IllegalArgumentException("module must not list itself as optional");
            }
        }
    }
}
