package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.Objects;

/** Convenience main-thread scanner wired to a live world handle for reflective probing. */
public final class McStationScanner extends StationScanner {

    public McStationScanner(WorldQuery worldQuery, Object world) {
        super(Objects.requireNonNull(worldQuery, "worldQuery"),
                new McMachineProbe(Objects.requireNonNull(world, "world")));
    }

    public McStationScanner(WorldQuery worldQuery, Object world, StationSnapshotCache cache) {
        super(Objects.requireNonNull(worldQuery, "worldQuery"),
                new McMachineProbe(Objects.requireNonNull(world, "world")),
                Objects.requireNonNull(cache, "cache"));
    }
}
