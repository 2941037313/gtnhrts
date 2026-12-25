package com.gtnhrts.rts.test.autocore.production.dispatch;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchBudget;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchPolicy;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchRequest;
import com.gtnhrts.rts.autocore.production.dispatch.StageRequirements;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

final class DispatchFixtures {
    private DispatchFixtures() {
    }

    static Observation observation() {
        return new Observation(10L, 1L, "dispatch-test", Confidence.OBSERVED);
    }

    static Station station(String id, int x, String group, int tier, Set<String> portNames) {
        return stationAt(id, 0, x, group, tier, 0, true, Set.of(1), Evidence.CONFIRMED, TriState.YES,
                TriState.YES, false, portNames);
    }

    static Station stationAt(String id, int dimension, int x, String group, int tier, int heatK, boolean cleanroom,
            Set<Integer> circuits, Evidence evidence, TriState structure, TriState maintenance, boolean active,
            boolean powered, Set<String> portNames) {
        MachineSpec spec = new MachineSpec("machine:" + id, group, EnumSet.allOf(RecipeKind.class), 10, 5000, true, true,
                4, 4, 4, 4, 10000, 10000);
        MachineCapability capability = new MachineCapability(tier, heatK, cleanroom, circuits, 4, 4, 4, 4, 10000,
                powered, Set.of(group), evidence);
        Set<PortId> ports = new LinkedHashSet<>();
        for (String name : portNames) {
            ports.add(new PortId(name));
        }
        return new Station(new StationId(id), new WorldPos(dimension, new BlockPos(x, 64, 0)), spec, capability,
                structure, maintenance, active, ports, observation());
    }

    static Station stationAt(String id, int dimension, int x, String group, int tier, int heatK, boolean cleanroom,
            Set<Integer> circuits, Evidence evidence, TriState structure, TriState maintenance, boolean active,
            Set<String> portNames) {
        return stationAt(id, dimension, x, group, tier, heatK, cleanroom, circuits, evidence, structure, maintenance,
                active, true, portNames);
    }

    static PortRef port(String id, int x, PortKind kind, Set<String> owners, Set<String> occupiedBy) {
        Set<StationId> ownerIds = new LinkedHashSet<>();
        for (String owner : owners) {
            ownerIds.add(new StationId(owner));
        }
        Set<StationId> occupied = new LinkedHashSet<>();
        for (String holder : occupiedBy) {
            occupied.add(new StationId(holder));
        }
        return new PortRef(new PortId(id), new WorldPos(0, new BlockPos(x, 64, 0)), kind, 1, ownerIds, Set.of(),
                occupied, null);
    }

    static PortRef port(String id, Set<String> owners) {
        return port(id, 0, PortKind.ITEM_IN, owners, Set.of());
    }

    static PortRef port(String id, PortKind kind, Set<String> owners, Set<String> occupiedBy) {
        return port(id, 0, kind, owners, occupiedBy);
    }

    static SharedPortGroup topoGroup(String id, Set<String> members, Set<String> inputs, Set<String> outputs,
            Set<String> energy) {
        return new SharedPortGroup(id, stations(members), ports(inputs), ports(outputs), ports(energy));
    }

    static PortTopology topology(long revision, List<PortRef> ports, List<SharedPortGroup> groups) {
        return new PortTopology("topo-test", revision, ports, Map.of(), groups, observation());
    }

    static PortTopology topology(List<PortRef> ports) {
        return topology(1L, ports, List.of());
    }

    static PlanStage stage(int batches, Set<String> requiredPorts, Optional<String> preferred, Set<StageFlag> flags) {
        Set<PortId> ports = ports(requiredPorts);
        return new PlanStage(0, "stage-0", RecipeId.parse("test:dispatch"), batches, Map.of(), Map.of(), Map.of(),
                List.of(), 0, preferred.map(StationId::new), ports, flags);
    }

    static PlanStage stage(int batches, Set<String> requiredPorts) {
        return stage(batches, requiredPorts, Optional.empty(), Set.of());
    }

    static Set<PortId> ports(Set<String> names) {
        Set<PortId> out = new LinkedHashSet<>();
        for (String name : names) {
            out.add(new PortId(name));
        }
        return java.util.Collections.unmodifiableSet(out);
    }

    static Set<StationId> stations(Set<String> names) {
        Set<StationId> out = new LinkedHashSet<>();
        for (String name : names) {
            out.add(new StationId(name));
        }
        return java.util.Collections.unmodifiableSet(out);
    }

    static DispatchPolicy policy(int maxParallel) {
        return new DispatchPolicy(true, true, true, maxParallel, true, DispatchBudget.standard(), false,
                Integer.MAX_VALUE);
    }

    static DispatchPolicy policy(int maxParallel, int maxBatchesPerStation, DispatchBudget budget,
            boolean allowSubstitute, boolean allowUnverified, boolean preferDistance, boolean preferSpeed) {
        return new DispatchPolicy(allowSubstitute, preferDistance, preferSpeed, maxParallel, true, budget,
                allowUnverified, maxBatchesPerStation);
    }

    static DispatchRequest request(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
            DispatchPolicy policy) {
        return request(stage, stations, topology, claims, policy, CancelToken.none(), null, null, 0L, null);
    }

    static DispatchRequest request(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
            DispatchPolicy policy, StageRequirements requirements, WorldPos referencePos, long tick) {
        return request(stage, stations, topology, claims, policy, CancelToken.none(), requirements, referencePos, tick,
                null);
    }

    static DispatchRequest request(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
            DispatchPolicy policy, StageRequirements requirements, WorldPos referencePos, long tick,
            SharedGroupRegistry groups) {
        return request(stage, stations, topology, claims, policy, CancelToken.none(), requirements, referencePos, tick,
                groups);
    }

    static DispatchRequest request(PlanStage stage, List<Station> stations, PortTopology topology, List<PortClaim> claims,
            DispatchPolicy policy, CancelToken cancel, StageRequirements requirements, WorldPos referencePos, long tick,
            SharedGroupRegistry groups) {
        return new DispatchRequest(stage, stations, topology, claims, policy, cancel, requirements, referencePos, tick,
                groups);
    }
}
