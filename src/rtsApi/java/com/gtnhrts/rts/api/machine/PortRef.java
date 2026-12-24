package com.gtnhrts.rts.api.machine;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Physical port with explicit owners, linked containers and current occupiers. */
public record PortRef(
        PortId id,
        WorldPos pos,
        PortKind kind,
        int capacity,
        Set<StationId> owners,
        Set<PortId> linked,
        Set<StationId> occupiedBy,
        String fluidFilter) {

    public PortRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(kind, "kind");
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0");
        }
        owners = copyStations(owners, "owners");
        linked = copyPorts(linked);
        occupiedBy = copyStations(occupiedBy, "occupiedBy");
    }

    private static Set<StationId> copyStations(Set<StationId> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashSet<StationId> copy = new LinkedHashSet<>();
        for (StationId station : source) {
            copy.add(Objects.requireNonNull(station, name + " entry"));
        }
        return Collections.unmodifiableSet(copy);
    }

    private static Set<PortId> copyPorts(Set<PortId> source) {
        Objects.requireNonNull(source, "linked");
        LinkedHashSet<PortId> copy = new LinkedHashSet<>();
        for (PortId port : source) {
            copy.add(Objects.requireNonNull(port, "linked port"));
        }
        return Collections.unmodifiableSet(copy);
    }
}
