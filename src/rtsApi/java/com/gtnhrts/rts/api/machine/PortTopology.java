package com.gtnhrts.rts.api.machine;

import com.gtnhrts.rts.api.world.Observation;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable port topology snapshot with deep-copied station attachments. */
public record PortTopology(
        String topologyId,
        long revision,
        List<PortRef> ports,
        Map<StationId, Set<PortId>> attachments,
        List<SharedPortGroup> groups,
        Observation observation) {

    public PortTopology {
        Objects.requireNonNull(topologyId, "topologyId");
        if (topologyId.isEmpty()) {
            throw new IllegalArgumentException("topologyId must not be empty");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        ports = List.copyOf(Objects.requireNonNull(ports, "ports"));
        attachments = copyAttachments(attachments);
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        Objects.requireNonNull(observation, "observation");
    }

    private static Map<StationId, Set<PortId>> copyAttachments(Map<StationId, Set<PortId>> source) {
        Objects.requireNonNull(source, "attachments");
        LinkedHashMap<StationId, Set<PortId>> copy = new LinkedHashMap<>();
        for (Map.Entry<StationId, Set<PortId>> entry : source.entrySet()) {
            StationId station = Objects.requireNonNull(entry.getKey(), "attachment station");
            Set<PortId> sourcePorts = Objects.requireNonNull(entry.getValue(), "attachment ports");
            LinkedHashSet<PortId> portCopy = new LinkedHashSet<>();
            for (PortId port : sourcePorts) {
                portCopy.add(Objects.requireNonNull(port, "attachment port"));
            }
            copy.put(station, Collections.unmodifiableSet(portCopy));
        }
        return Collections.unmodifiableMap(copy);
    }
}
