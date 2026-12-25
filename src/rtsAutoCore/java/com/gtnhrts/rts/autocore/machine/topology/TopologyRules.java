package com.gtnhrts.rts.autocore.machine.topology;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.StationId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Pure explicit-evidence rules: adjacency never creates sharing and a physical port is counted once. */
public final class TopologyRules {
    static final Comparator<TopologyIssue> ISSUE_ORDER = Comparator.comparing(TopologyIssue::code)
            .thenComparing(issue -> issue.portId() == null ? "" : issue.portId())
            .thenComparing(issue -> issue.groupId() == null ? "" : issue.groupId())
            .thenComparing(TopologyIssue::detail);

    private TopologyRules() {
    }

    public record Capacity(long itemInSlots, long itemOutSlots, long fluidInMb, long fluidOutMb,
            long energy, long maintenance) {
        public Capacity {
            if (itemInSlots < 0 || itemOutSlots < 0 || fluidInMb < 0 || fluidOutMb < 0
                    || energy < 0 || maintenance < 0) throw new IllegalArgumentException("negative capacity");
        }

        public static Capacity zero() {
            return new Capacity(0L, 0L, 0L, 0L, 0L, 0L);
        }

        public long materialTotal() {
            return Math.addExact(Math.addExact(itemInSlots, itemOutSlots), Math.addExact(fluidInMb, fluidOutMb));
        }

        Capacity plus(PortKind kind, long amount) {
            return switch (kind) {
                case ITEM_IN -> new Capacity(Math.addExact(itemInSlots, amount), itemOutSlots, fluidInMb,
                        fluidOutMb, energy, maintenance);
                case ITEM_OUT -> new Capacity(itemInSlots, Math.addExact(itemOutSlots, amount), fluidInMb,
                        fluidOutMb, energy, maintenance);
                case FLUID_IN -> new Capacity(itemInSlots, itemOutSlots, Math.addExact(fluidInMb, amount),
                        fluidOutMb, energy, maintenance);
                case FLUID_OUT -> new Capacity(itemInSlots, itemOutSlots, fluidInMb,
                        Math.addExact(fluidOutMb, amount), energy, maintenance);
                case ENERGY -> new Capacity(itemInSlots, itemOutSlots, fluidInMb, fluidOutMb,
                        Math.addExact(energy, amount), maintenance);
                case MAINT -> new Capacity(itemInSlots, itemOutSlots, fluidInMb, fluidOutMb, energy,
                        Math.addExact(maintenance, amount));
            };
        }
    }

    public static TopologyValidation validate(PortTopology topology) {
        if (topology == null) throw new IllegalArgumentException("topology");
        List<TopologyIssue> issues = new ArrayList<>();
        LinkedHashSet<PortId> badPorts = new LinkedHashSet<>();
        LinkedHashSet<String> badGroups = new LinkedHashSet<>();
        Map<PortId, Integer> counts = new LinkedHashMap<>();
        for (PortRef port : topology.ports()) counts.merge(port.id(), 1, Integer::sum);
        LinkedHashMap<PortId, PortRef> ports = new LinkedHashMap<>();
        for (PortRef port : topology.ports()) {
            if (counts.get(port.id()) > 1) {
                badPorts.add(port.id());
                add(issues, TopologyCodes.DUPLICATE, port.id().value(), null, "duplicatePort");
                continue;
            }
            if (port.capacity() == 0) {
                badPorts.add(port.id());
                add(issues, TopologyCodes.INVALID, port.id().value(), null, "invalidCapacity");
            }
            if (port.owners().isEmpty()) {
                badPorts.add(port.id());
                add(issues, TopologyCodes.UNKNOWN, port.id().value(), null, "unknownOwners");
            }
            ports.putIfAbsent(port.id(), port);
        }
        LinkedHashSet<String> seenGroups = new LinkedHashSet<>();
        Map<PortId, String> claimed = new LinkedHashMap<>();
        for (SharedPortGroup group : topology.groups()) {
            if (!seenGroups.add(group.groupId())) {
                badGroups.add(group.groupId());
                add(issues, TopologyCodes.DUPLICATE, null, group.groupId(), "duplicateGroup");
            }
            if (group.members().isEmpty()) {
                badGroups.add(group.groupId());
                add(issues, TopologyCodes.INVALID, null, group.groupId(), "groupWithoutMembers");
            }
        }
        for (SharedPortGroup group : topology.groups()) {
            boolean groupBad = badGroups.contains(group.groupId());
            Set<PortId> reported = new LinkedHashSet<>();
            for (Map.Entry<String, Set<PortId>> category : List.of(
                    Map.entry("inputs", group.sharedInputs()),
                    Map.entry("outputs", group.sharedOutputs()),
                    Map.entry("energy", group.sharedEnergy()))) {
                for (PortId portId : category.getValue()) {
                    PortRef port = ports.get(portId);
                    if (port == null) {
                        badGroups.add(group.groupId());
                        add(issues, TopologyCodes.UNKNOWN, portId.value(), group.groupId(), "missingGroupPort");
                        continue;
                    }
                    if (!kindAllowed(category.getKey(), port.kind())) {
                        badGroups.add(group.groupId());
                        badPorts.add(portId);
                        add(issues, TopologyCodes.CONFLICT, portId.value(), group.groupId(), "kindConflict");
                    }
                    if (!group.members().isEmpty() && !(port.owners().containsAll(group.members())
                            && group.members().containsAll(port.owners()))) {
                        badGroups.add(group.groupId());
                        badPorts.add(portId);
                        add(issues, TopologyCodes.CONFLICT, portId.value(), group.groupId(), "ownershipMismatch");
                    }
                    String prior = claimed.putIfAbsent(portId, group.groupId());
                    if (prior != null || reported.contains(portId)) {
                        badGroups.add(group.groupId());
                        badGroups.add(prior);
                        badPorts.add(portId);
                        add(issues, TopologyCodes.DUPLICATE, portId.value(), group.groupId(), "duplicateSharedPort");
                    } else {
                        reported.add(portId);
                    }
                }
            }
        }
        // A conflicted group is never partially planned: all of its physical references are visible
        // as unknown until the explicit binding is corrected.
        for (SharedPortGroup group : topology.groups()) {
            if (badGroups.contains(group.groupId())) {
                badPorts.addAll(group.sharedInputs());
                badPorts.addAll(group.sharedOutputs());
                badPorts.addAll(group.sharedEnergy());
            }
        }
        return new TopologyValidation(issues, badPorts, badGroups);
    }

    private static boolean kindAllowed(String category, PortKind kind) {
        return switch (category) {
            case "inputs" -> kind == PortKind.ITEM_IN || kind == PortKind.FLUID_IN;
            case "outputs" -> kind == PortKind.ITEM_OUT || kind == PortKind.FLUID_OUT;
            case "energy" -> kind == PortKind.ENERGY;
            default -> false;
        };
    }

    private static void add(List<TopologyIssue> issues, String code, String port, String group, String detail) {
        TopologyIssue issue = new TopologyIssue(code, port, group, detail);
        if (!issues.contains(issue)) issues.add(issue);
    }

    /** Physical ports counted once each, regardless of owner or number of controllers. */
    public static Capacity totalPhysicalCapacity(PortTopology topology, TopologyValidation validation) {
        Capacity total = Capacity.zero();
        for (Map.Entry<PortId, PortRef> entry : eligiblePorts(topology, validation).entrySet()) {
            total = total.plus(entry.getValue().kind(), entry.getValue().capacity());
        }
        return total;
    }

    public static Capacity totalPhysicalCapacity(PortTopology topology) {
        return totalPhysicalCapacity(topology, validate(topology));
    }

    /** Per-controller accessible physical capacity, each accessible port counted once. */
    public static Optional<Capacity> capacityForOwner(PortTopology topology, StationId owner) {
        if (topology == null || owner == null) throw new IllegalArgumentException("topology/owner");
        TopologyValidation validation = validate(topology);
        Capacity total = Capacity.zero();
        boolean owned = false;
        for (Map.Entry<PortId, PortRef> entry : eligiblePorts(topology, validation).entrySet()) {
            if (entry.getValue().owners().contains(owner)) {
                owned = true;
                total = total.plus(entry.getValue().kind(), entry.getValue().capacity());
            }
        }
        return owned ? Optional.of(total) : Optional.empty();
    }

    /** Shared group sums only explicit eligible distinct physical ports once, never members*capacity. */
    public static Capacity sharedGroupCapacity(PortTopology topology, String groupId) {
        if (topology == null || groupId == null) throw new IllegalArgumentException("topology/group");
        TopologyValidation validation = validate(topology);
        if (!validation.groupEligible(groupId)) return Capacity.zero();
        SharedPortGroup group = null;
        for (SharedPortGroup candidate : topology.groups()) {
            if (candidate.groupId().equals(groupId)) {
                group = candidate;
                break;
            }
        }
        if (group == null) return Capacity.zero();
        LinkedHashSet<PortId> unique = new LinkedHashSet<>();
        unique.addAll(group.sharedInputs());
        unique.addAll(group.sharedOutputs());
        unique.addAll(group.sharedEnergy());
        Capacity total = Capacity.zero();
        Map<PortId, PortRef> ports = eligiblePorts(topology, validation);
        for (PortId id : unique) {
            PortRef port = ports.get(id);
            if (port != null) total = total.plus(port.kind(), port.capacity());
        }
        return total;
    }

    public static Set<PortId> explicitSharedPorts(PortTopology topology, TopologyValidation validation) {
        LinkedHashSet<PortId> result = new LinkedHashSet<>();
        Set<String> seenGroups = new LinkedHashSet<>();
        for (SharedPortGroup group : topology.groups()) {
            if (!seenGroups.add(group.groupId()) || !validation.groupEligible(group.groupId())) continue;
            for (PortId id : group.sharedInputs()) if (validation.eligible(id)) result.add(id);
            for (PortId id : group.sharedOutputs()) if (validation.eligible(id)) result.add(id);
            for (PortId id : group.sharedEnergy()) if (validation.eligible(id)) result.add(id);
        }
        return java.util.Collections.unmodifiableSet(result);
    }

    public static boolean planEligible(PortTopology topology, PortId portId) {
        TopologyValidation validation = validate(topology);
        if (!validation.eligible(portId)) return false;
        for (PortRef port : topology.ports()) {
            if (port.id().equals(portId)) {
                // Shared outputs/energy cannot be silently assigned a quantity by topology; eligibility
                // means the physical capacity may be consumed once, not that its owner is guessed.
                return true;
            }
        }
        return false;
    }

    private static LinkedHashMap<PortId, PortRef> eligiblePorts(PortTopology topology,
            TopologyValidation validation) {
        LinkedHashMap<PortId, PortRef> result = new LinkedHashMap<>();
        for (PortRef port : topology.ports()) {
            if (validation.eligible(port.id()) && port.capacity() > 0) result.putIfAbsent(port.id(), port);
        }
        return result;
    }
}
