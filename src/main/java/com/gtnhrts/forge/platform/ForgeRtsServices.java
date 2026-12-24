package com.gtnhrts.forge.platform;

import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import java.util.Objects;
import java.util.Optional;

/** Read-only RtsServices view over the P008 service registry. */
public final class ForgeRtsServices implements RtsServices {

    private final ServiceRegistry registry;

    public ForgeRtsServices(ServiceRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public <T> Optional<T> find(Class<T> type) {
        return registry.find(Objects.requireNonNull(type, "type"));
    }

    @Override
    public <T> T require(Class<T> type) {
        return registry.require(Objects.requireNonNull(type, "type"));
    }

    @Override
    public boolean has(Class<?> type) {
        return registry.find(Objects.requireNonNull(type, "type")).isPresent();
    }
}
