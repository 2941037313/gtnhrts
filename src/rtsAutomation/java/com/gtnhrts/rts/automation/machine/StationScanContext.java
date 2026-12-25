package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import java.util.Objects;

/** One deterministic scan request. maxStations defaults to 512 through {@link #of}. */
public record StationScanContext(ViewScope scope, long tick, MachineCatalog catalog, int maxStations) {

    public static final int DEFAULT_MAX_STATIONS = 512;

    public StationScanContext {
        Objects.requireNonNull(scope, "scope");
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        Objects.requireNonNull(catalog, "catalog");
        if (maxStations <= 0) {
            throw new IllegalArgumentException("maxStations must be > 0");
        }
    }

    public static StationScanContext of(ViewScope scope, long tick, MachineCatalog catalog) {
        return new StationScanContext(scope, tick, catalog, DEFAULT_MAX_STATIONS);
    }
}
