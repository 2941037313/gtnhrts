package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.router.WireRouter;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.wire.WiringRouter;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import java.util.Objects;

/**
 * Main-thread assembly helper. Registers the single architect.wire driver with the real task
 * service; the caller supplies real/fake P029/protection/material/signal bindings explicitly.
 */
public final class WiringServiceWiring {
    private final WiringRouter router;
    private final WireTypeCatalog catalog;
    private final WorldQuery query;
    private final ProtectionPolicy protection;
    private final WireMaterialPort materials;
    private final WireLoadVerifier loadVerifier;
    private final WireSignalReader signals;
    public WiringServiceWiring(WiringRouter router, WireTypeCatalog catalog, WorldQuery query,
            ProtectionPolicy protection, WireMaterialPort materials, WireLoadVerifier loadVerifier,
            WireSignalReader signals) {
        this.router = Objects.requireNonNull(router, "router");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.query = Objects.requireNonNull(query, "query");
        this.protection = Objects.requireNonNull(protection, "protection");
        this.materials = Objects.requireNonNull(materials, "materials");
        this.loadVerifier = Objects.requireNonNull(loadVerifier, "loadVerifier");
        this.signals = Objects.requireNonNull(signals, "signals");
    }
    public static WiringRouter routerFor(WireTypeCatalog catalog) {
        return new WireRouter(Objects.requireNonNull(catalog, "catalog"));
    }
    public WiringTaskDriver createDriver() {
        return new WiringTaskDriver(router, catalog, query, protection, materials, loadVerifier, signals);
    }
    /** Registers exactly once; TaskServiceImpl/TaskRuntime rejects duplicate kinds. */
    public WiringTaskDriver install(TaskServiceImpl service) {
        Objects.requireNonNull(service, "service");
        WiringTaskDriver driver = createDriver();
        service.registerDriver(driver);
        return driver;
    }
}
