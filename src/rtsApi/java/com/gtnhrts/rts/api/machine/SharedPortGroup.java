package com.gtnhrts.rts.api.machine;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Explicit shared-port group; never inferred from adjacency. */
public record SharedPortGroup(
        String groupId,
        Set<StationId> members,
        Set<PortId> sharedInputs,
        Set<PortId> sharedOutputs,
        Set<PortId> sharedEnergy) {

    public SharedPortGroup {
        Objects.requireNonNull(groupId, "groupId");
        if (groupId.isEmpty()) {
            throw new IllegalArgumentException("groupId must not be empty");
        }
        members = copyStations(members);
        sharedInputs = copyPorts(sharedInputs, "sharedInputs");
        sharedOutputs = copyPorts(sharedOutputs, "sharedOutputs");
        sharedEnergy = copyPorts(sharedEnergy, "sharedEnergy");
    }

    private static Set<StationId> copyStations(Set<StationId> source) {
        Objects.requireNonNull(source, "members");
        LinkedHashSet<StationId> copy = new LinkedHashSet<>();
        for (StationId station : source) {
            copy.add(Objects.requireNonNull(station, "member"));
        }
        return Collections.unmodifiableSet(copy);
    }

    private static Set<PortId> copyPorts(Set<PortId> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashSet<PortId> copy = new LinkedHashSet<>();
        for (PortId port : source) {
            copy.add(Objects.requireNonNull(port, name + " port"));
        }
        return Collections.unmodifiableSet(copy);
    }
}
