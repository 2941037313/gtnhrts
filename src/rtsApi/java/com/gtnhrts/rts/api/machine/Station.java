package com.gtnhrts.rts.api.machine;

import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Immutable station observation; world TriState is shared, never redefined here. */
public record Station(
        StationId id,
        WorldPos pos,
        MachineSpec spec,
        MachineCapability capability,
        TriState structure,
        TriState maintenance,
        boolean active,
        Set<PortId> ports,
        Observation observation) {

    public Station {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(structure, "structure");
        Objects.requireNonNull(maintenance, "maintenance");
        ports = copyPorts(ports);
        Objects.requireNonNull(observation, "observation");
    }

    private static Set<PortId> copyPorts(Set<PortId> source) {
        Objects.requireNonNull(source, "ports");
        LinkedHashSet<PortId> copy = new LinkedHashSet<>();
        for (PortId port : source) {
            copy.add(Objects.requireNonNull(port, "port"));
        }
        return Collections.unmodifiableSet(copy);
    }
}
