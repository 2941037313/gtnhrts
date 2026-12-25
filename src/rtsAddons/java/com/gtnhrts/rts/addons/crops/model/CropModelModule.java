package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;
import java.util.Optional;

/**
 * Default-off crop model module facade. It has no static singleton/cache, starts no threads, does
 * not read or write files/world state and never evaluates or builds a field automatically.
 * Disabling simply drops the registry reference; P122/P124 data is outside this package and is
 * never touched. Re-enabling creates a new instance and loads a fresh catalog on demand.
 */
public final class CropModelModule {

    private final CropCatalogRegistry registry;
    private final boolean enabled;

    /** Default-off module with no registry. */
    public CropModelModule() {
        this.registry = null;
        this.enabled = false;
    }

    private CropModelModule(CropCatalogRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.enabled = true;
    }

    public static CropModelModule disabled() {
        return new CropModelModule();
    }

    public static CropModelModule enabled(CropCatalogRegistry registry) {
        return new CropModelModule(registry);
    }

    public boolean enabled() {
        return enabled;
    }

    /** Empty for a disabled module; each enabled call asks the registry to build a fresh catalog. */
    public Optional<CropCatalog> catalog() {
        return enabled ? Optional.of(registry.catalog()) : Optional.empty();
    }

    public Optional<CropCatalogRegistry> registry() {
        return Optional.ofNullable(registry);
    }
}
