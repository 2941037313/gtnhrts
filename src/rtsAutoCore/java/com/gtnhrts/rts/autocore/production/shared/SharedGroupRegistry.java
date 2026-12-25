package com.gtnhrts.rts.autocore.production.shared;

import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Immutable registry of explicitly declared C05 shared groups. Members, ports and capacity
 * come only from the supplied definitions; nothing is inferred from topology adjacency.
 */
public final class SharedGroupRegistry {

    /** Stable failure carrying one of the frozen C05 RTS-EXEC-xxx codes. */
    public static final class Rejection extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final String code;

        public Rejection(String code, String detail) {
            super(Objects.requireNonNull(code, "code") + ": " + Objects.requireNonNull(detail, "detail"));
            if (!code.matches("RTS-EXEC-[0-9]{3}")) {
                throw new IllegalArgumentException("invalid execution code");
            }
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final long topologyRevision;
    private final Map<String, SharedGroup> byId;
    private final List<SharedGroup> ordered;

    public SharedGroupRegistry(List<SharedGroup> groups, long topologyRevision) {
        this(groups, topologyRevision, null);
    }

    public SharedGroupRegistry(List<SharedGroup> groups, PortTopology topology) {
        this(groups, Objects.requireNonNull(topology, "topology").revision(), topology);
    }

    private SharedGroupRegistry(List<SharedGroup> groups, long topologyRevision, PortTopology topology) {
        if (topologyRevision < 0) {
            throw new IllegalArgumentException("topologyRevision must be >= 0");
        }
        Objects.requireNonNull(groups, "groups");
        Set<String> topologyPorts = new LinkedHashSet<>();
        Set<String> topologyStations = new LinkedHashSet<>();
        if (topology != null) {
            for (PortRef port : topology.ports()) {
                if (port != null) {
                    topologyPorts.add(port.id().value());
                    for (StationId owner : port.owners()) {
                        topologyStations.add(owner.value());
                    }
                }
            }
            for (StationId station : topology.attachments().keySet()) {
                topologyStations.add(station.value());
            }
        }
        TreeMap<String, SharedGroup> sorted = new TreeMap<>();
        for (SharedGroup group : groups) {
            validate(group, topology, topologyPorts, topologyStations);
            if (sorted.put(group.groupId(), group) != null) {
                throw new Rejection("RTS-EXEC-007", "duplicate shared group " + group.groupId());
            }
        }
        this.topologyRevision = topologyRevision;
        this.byId = Collections.unmodifiableMap(sorted);
        this.ordered = List.copyOf(sorted.values());
    }

    private static void validate(SharedGroup group, PortTopology topology, Set<String> topologyPorts,
            Set<String> topologyStations) {
        if (group == null) {
            throw new Rejection("RTS-EXEC-007", "null shared group");
        }
        if (group.capacity() <= 0) {
            throw new Rejection("RTS-EXEC-007", "capacity must be > 0");
        }
        if (group.memberStations().isEmpty()) {
            throw new Rejection("RTS-EXEC-007", "group has no explicit members");
        }
        boolean fluid = group.kind() == SharedKind.INPUT_FLUID || group.kind() == SharedKind.OUTPUT_FLUID
                || group.kind() == SharedKind.SHARED_TANK;
        if (fluid && (group.fluidKeyOrNull() == null || group.fluidKeyOrNull().isBlank())) {
            throw new Rejection("RTS-EXEC-007", "fluid group requires an explicit fluid key");
        }
        if (!fluid && group.fluidKeyOrNull() != null) {
            throw new Rejection("RTS-EXEC-007", "only fluid groups may declare a fluid key");
        }
        if (group.kind() != SharedKind.ENERGY && group.ports().isEmpty()) {
            throw new Rejection("RTS-EXEC-007", "non-energy group requires explicit ports");
        }
        for (String port : group.ports()) {
            if (port == null || port.isBlank()) {
                throw new Rejection("RTS-EXEC-007", "blank port id");
            }
            if (topology != null && !topologyPorts.contains(port)) {
                throw new Rejection("RTS-EXEC-007", "port not present in topology");
            }
        }
        for (String station : group.memberStations()) {
            if (station == null || station.isBlank()) {
                throw new Rejection("RTS-EXEC-007", "blank member station id");
            }
            if (topology != null && !topologyStations.contains(station)) {
                throw new Rejection("RTS-EXEC-007", "member not present in topology");
            }
        }
    }

    public long topologyRevision() {
        return topologyRevision;
    }

    /** Groups sorted by groupId. */
    public List<SharedGroup> groups() {
        return ordered;
    }

    public Optional<SharedGroup> find(String groupId) {
        if (groupId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byId.get(groupId));
    }

    /** Missing/noncandidate identity is RTS-EXEC-007, never an inferred group. */
    public SharedGroup require(String groupId) {
        return find(groupId).orElseThrow(() -> new Rejection("RTS-EXEC-007", "unknown shared group"));
    }

    public List<SharedGroup> groupsOf(SharedKind kind) {
        Objects.requireNonNull(kind, "kind");
        List<SharedGroup> out = new ArrayList<>();
        for (SharedGroup group : ordered) {
            if (group.kind() == kind) {
                out.add(group);
            }
        }
        return List.copyOf(out);
    }
}
