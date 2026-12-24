package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.module.ModuleDescriptor;
import java.util.Objects;

/** Pure discovery input handed to the registry by P014/main; scanning itself is outside this package. */
public record ModuleCandidate(ModuleDescriptor descriptor, ModuleFactory factory, String origin) {

    public ModuleCandidate {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(origin, "origin");
    }
}
