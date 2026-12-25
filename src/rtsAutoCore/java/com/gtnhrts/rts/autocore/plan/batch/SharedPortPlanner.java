package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.autocore.machine.MachineTierTable;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import com.gtnhrts.rts.autocore.plan.core.BatchRequest;
import com.gtnhrts.rts.autocore.plan.core.BatchShard;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Explicit-topology-only shared-port arithmetic. Capacity of each physical port is counted
 * once per group/category; no adjacency inference and no OutputOwner/PortClaim is created.
 */
public final class SharedPortPlanner {

    /** Package-facing detailed result used by SlotBatchPlanner to retain typed 015 context. */
    record Detailed(SharedPortConstraint constraint, Map<String, Object> diagnosticArgs) {
        Detailed {
            Objects.requireNonNull(constraint, "constraint");
            diagnosticArgs = Collections.unmodifiableMap(
                    new LinkedHashMap<>(Objects.requireNonNull(diagnosticArgs, "diagnosticArgs")));
        }
    }

    private record GroupFailure(String reason, String groupId, String portId, String section,
            Set<StationId> owners, Set<StationId> members) {
    }

    private SharedPortPlanner() {
    }

    public static SharedPortConstraint constrain(BatchRequest request, Recipe recipe, int batches,
            List<BatchShard> shards) {
        return constrainDetailed(request, recipe, batches, shards).constraint();
    }

    static Detailed constrainDetailed(BatchRequest request, Recipe recipe, int batches,
            List<BatchShard> shards) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(shards, "shards");
        if (batches <= 0 || !recipe.equals(request.recipe())) {
            throw new IllegalArgumentException("batches must be > 0 and recipe must match request");
        }
        List<BatchShard> shardCopy = new ArrayList<>();
        long shardBatches = 0L;
        for (BatchShard shard : shards) {
            shardCopy.add(Objects.requireNonNull(shard, "shard"));
            shardBatches += shard.batches();
        }
        if (shardCopy.isEmpty() || shardBatches != batches) {
            throw new IllegalArgumentException("shards must be non-empty and sum to batches");
        }
        shardCopy.sort(Comparator.comparingInt(BatchShard::index));
        for (int i = 0; i < shardCopy.size(); i++) {
            if (shardCopy.get(i).index() != i) {
                throw new IllegalArgumentException("shard indexes must be contiguous");
            }
        }
        PortTopology topology = request.topology();
        if (topology.groups().isEmpty()) {
            return new Detailed(SharedPortConstraint.ok(Set.of(), List.of(), 0, 0), Map.of());
        }

        Map<String, PortRef> ports = new TreeMap<>();
        for (PortRef port : topology.ports()) {
            if (ports.put(port.id().value(), port) != null) {
                return fail(request, BatchDiagnostics.PORT_CONFLICT, "", port.id().value(),
                        "topology", null, null, 0, 0);
            }
        }
        Map<String, SharedPortGroup> groups = new TreeMap<>();
        for (SharedPortGroup group : topology.groups()) {
            if (groups.put(group.groupId(), group) != null) {
                return fail(request, BatchDiagnostics.PORT_CONFLICT, group.groupId(), "",
                        "groups", null, null, 0, 0);
            }
        }
        Map<String, String> portOwnerGroup = new LinkedHashMap<>();
        for (SharedPortGroup group : groups.values()) {
            GroupFailure failure = validateGroup(group, ports, portOwnerGroup);
            if (failure != null) {
                return fail(request, failure.reason(), failure.groupId(), failure.portId(),
                        failure.section(), failure.owners(), failure.members(), 0, 0);
            }
        }

        Map<StationId, Station> eligibleStations = new LinkedHashMap<>();
        for (Station station : request.eligibleStations()) {
            eligibleStations.putIfAbsent(station.id(), station);
        }
        List<Station> shardStations = new ArrayList<>();
        for (BatchShard shard : shardCopy) {
            shardStations.add(shard.preferredStation() == null ? null
                    : eligibleStations.get(shard.preferredStation()));
        }

        Demands demands = Demands.from(recipe);
        TreeSet<PortId> requiredPorts = new TreeSet<>(Comparator.comparing(PortId::value));
        Map<String, Boolean> chainPairs = new LinkedHashMap<>();
        long bestDemand = -1L;
        long bestCapacity = 0L;
        for (SharedPortGroup group : groups.values()) {
            List<Integer> memberShards = new ArrayList<>();
            for (int i = 0; i < shardStations.size(); i++) {
                Station station = shardStations.get(i);
                if (station != null && group.members().contains(station.id())) {
                    memberShards.add(i);
                }
            }
            if (memberShards.isEmpty()) {
                continue;
            }
            Set<PortId> itemIn = new TreeSet<>(Comparator.comparing(PortId::value));
            Set<PortId> fluidIn = new TreeSet<>(Comparator.comparing(PortId::value));
            Set<PortId> itemOut = new TreeSet<>(Comparator.comparing(PortId::value));
            Set<PortId> fluidOut = new TreeSet<>(Comparator.comparing(PortId::value));
            Set<PortId> energy = new TreeSet<>(Comparator.comparing(PortId::value));
            for (PortId id : group.sharedInputs()) {
                PortKind kind = ports.get(id.value()).kind();
                if (kind == PortKind.ITEM_IN && demands.needsItemIn) {
                    itemIn.add(id);
                } else if (kind == PortKind.FLUID_IN && demands.needsFluidIn) {
                    fluidIn.add(id);
                }
            }
            for (PortId id : group.sharedOutputs()) {
                PortKind kind = ports.get(id.value()).kind();
                if (kind == PortKind.ITEM_OUT && demands.needsItemOut) {
                    itemOut.add(id);
                } else if (kind == PortKind.FLUID_OUT && demands.needsFluidOut) {
                    fluidOut.add(id);
                }
            }
            if (demands.energyPerBatch > 0) {
                energy.addAll(group.sharedEnergy());
            }
            requiredPorts.addAll(itemIn);
            requiredPorts.addAll(fluidIn);
            requiredPorts.addAll(itemOut);
            requiredPorts.addAll(fluidOut);
            requiredPorts.addAll(energy);
            if (!fluidIn.isEmpty() && !coversFluids(fluidIn, ports, demands.inputFluids)) {
                return fail(request, BatchDiagnostics.FILTER_CONFLICT, group.groupId(),
                        joinPorts(fluidIn), "fluid_input", null, group.members(), 0, 0);
            }
            if (!fluidOut.isEmpty() && !coversFluids(fluidOut, ports, demands.outputFluids)) {
                return fail(request, BatchDiagnostics.FILTER_CONFLICT, group.groupId(),
                        joinPorts(fluidOut), "fluid_output", null, group.members(), 0, 0);
            }

            int members = memberShards.size();
            long[] result = checkCapacity(ports, itemIn, demands.itemInPerBatch * members);
            if (result == null) {
                return capacityFailure(request, ports, group.groupId(), "item_in", itemIn,
                        demands.itemInPerBatch * members);
            }
            long[] best = choose(bestDemand, bestCapacity, result);
            if (best != null) {
                bestDemand = best[0];
                bestCapacity = best[1];
            }
            result = checkCapacity(ports, fluidIn, demands.fluidInPerBatch * members);
            if (result == null) {
                return capacityFailure(request, ports, group.groupId(), "fluid_input", fluidIn,
                        demands.fluidInPerBatch * members);
            }
            best = choose(bestDemand, bestCapacity, result);
            if (best != null) {
                bestDemand = best[0];
                bestCapacity = best[1];
            }
            result = checkCapacity(ports, itemOut, demands.itemOutPerBatch * members);
            if (result == null) {
                return capacityFailure(request, ports, group.groupId(), "item_output", itemOut,
                        demands.itemOutPerBatch * members);
            }
            best = choose(bestDemand, bestCapacity, result);
            if (best != null) {
                bestDemand = best[0];
                bestCapacity = best[1];
            }
            result = checkCapacity(ports, fluidOut, demands.fluidOutPerBatch * members);
            if (result == null) {
                return capacityFailure(request, ports, group.groupId(), "fluid_output", fluidOut,
                        demands.fluidOutPerBatch * members);
            }
            best = choose(bestDemand, bestCapacity, result);
            if (best != null) {
                bestDemand = best[0];
                bestCapacity = best[1];
            }
            result = checkCapacity(ports, energy, demands.energyPerBatch * members);
            if (result == null) {
                return capacityFailure(request, ports, group.groupId(), "energy", energy,
                        demands.energyPerBatch * members);
            }
            best = choose(bestDemand, bestCapacity, result);
            if (best != null) {
                bestDemand = best[0];
                bestCapacity = best[1];
            }

            boolean sharedOutput = !itemOut.isEmpty() || !fluidOut.isEmpty();
            boolean mixedInput = (!itemIn.isEmpty() || !fluidIn.isEmpty()) && demands.distinctInputs > 1;
            if (sharedOutput || mixedInput) {
                for (int i = 1; i < memberShards.size(); i++) {
                    int from = memberShards.get(i - 1);
                    int to = memberShards.get(i);
                    chainPairs.put(from + "|" + to, Boolean.TRUE);
                }
            }
        }
        List<BatchChain> chains = new ArrayList<>();
        for (Map.Entry<String, Boolean> entry : chainPairs.entrySet()) {
            String[] split = entry.getKey().split("\\|");
            int from = Integer.parseInt(split[0]);
            int to = Integer.parseInt(split[1]);
            chains.add(new BatchChain(from, to, entry.getValue()));
        }
        chains.sort(Comparator.comparingInt(BatchChain::fromShard)
                .thenComparingInt(BatchChain::toShard).thenComparing(BatchChain::sharedPort));
        int capacity = bestDemand < 0 ? 0 : saturate(bestCapacity);
        int demand = bestDemand < 0 ? 0 : saturate(bestDemand);
        return new Detailed(SharedPortConstraint.ok(requiredPorts, chains, capacity, demand),
                Map.of());
    }

    private static GroupFailure validateGroup(SharedPortGroup group, Map<String, PortRef> ports,
            Map<String, String> portOwnerGroup) {
        Set<PortId> seen = new LinkedHashSet<>();
        for (Map.Entry<String, Set<PortId>> section : List.of(
                Map.entry("in", group.sharedInputs()), Map.entry("out", group.sharedOutputs()),
                Map.entry("energy", group.sharedEnergy()))) {
            for (PortId id : section.getValue()) {
                if (!seen.add(id)) {
                    return new GroupFailure(BatchDiagnostics.PORT_CONFLICT, group.groupId(),
                            id.value(), section.getKey(), null, group.members());
                }
                String owner = portOwnerGroup.putIfAbsent(id.value(), group.groupId());
                if (owner != null) {
                    return new GroupFailure(BatchDiagnostics.PORT_CONFLICT, group.groupId(),
                            id.value(), section.getKey(), null, group.members());
                }
                PortRef ref = ports.get(id.value());
                if (ref == null) {
                    return new GroupFailure(BatchDiagnostics.UNKNOWN_PORT, group.groupId(),
                            id.value(), section.getKey(), null, group.members());
                }
                if (!ref.owners().equals(group.members())) {
                    return new GroupFailure(BatchDiagnostics.OWNER_MISMATCH, group.groupId(),
                            id.value(), section.getKey(), ref.owners(), group.members());
                }
                if (!kindAllowed(section.getKey(), ref.kind())) {
                    return new GroupFailure(BatchDiagnostics.TYPE_MISMATCH, group.groupId(),
                            id.value(), section.getKey(), ref.owners(), group.members());
                }
                if (ref.kind() == PortKind.FLUID_IN || ref.kind() == PortKind.FLUID_OUT) {
                    if (ref.fluidFilter() == null || ref.fluidFilter().isBlank()) {
                        return new GroupFailure(BatchDiagnostics.UNKNOWN_FILTER, group.groupId(),
                                id.value(), section.getKey(), ref.owners(), group.members());
                    }
                }
            }
        }
        return null;
    }

    private static boolean coversFluids(Set<PortId> relevant, Map<String, PortRef> ports,
            Set<String> requiredFluids) {
        Set<String> filters = new TreeSet<>();
        for (PortId id : relevant) {
            filters.add(ports.get(id.value()).fluidFilter());
        }
        return filters.containsAll(requiredFluids);
    }

    private static boolean kindAllowed(String section, PortKind kind) {
        return switch (section) {
            case "in" -> kind == PortKind.ITEM_IN || kind == PortKind.FLUID_IN;
            case "out" -> kind == PortKind.ITEM_OUT || kind == PortKind.FLUID_OUT;
            case "energy" -> kind == PortKind.ENERGY;
            default -> false;
        };
    }

    /** Returns {demand,capacity} when capacity suffices, otherwise null. */
    private static long[] checkCapacity(Map<String, PortRef> ports, Set<PortId> relevant,
            long demand) {
        if (relevant.isEmpty()) {
            return new long[]{0L, 0L};
        }
        long capacity = 0L;
        for (PortId id : relevant) {
            capacity += ports.get(id.value()).capacity();
        }
        return demand <= capacity ? new long[]{demand, capacity} : null;
    }

    private static Detailed capacityFailure(BatchRequest request, Map<String, PortRef> ports,
            String groupId, String section, Set<PortId> relevant, long demand) {
        long capacity = 0L;
        for (PortId id : relevant) {
            capacity += ports.get(id.value()).capacity();
        }
        return fail(request, BatchDiagnostics.CAPACITY, groupId, joinPorts(relevant), section,
                null, null, saturate(capacity), saturate(demand));
    }

    private static Detailed fail(BatchRequest request, String reason, String groupId,
            String portId, String section, Set<StationId> owners, Set<StationId> members,
            int capacity, int demand) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("resource", request.targetKey().canonical());
        args.put("stageIndex", request.stageIndex());
        args.put("reason", reason);
        if (groupId != null && !groupId.isBlank()) {
            args.put("groupId", groupId);
        }
        if (portId != null && !portId.isBlank()) {
            args.put("portId", portId);
        }
        if (section != null && !section.isBlank()) {
            args.put("section", section);
        }
        if (owners != null) {
            args.put("owner", joinStations(owners));
        }
        if (members != null) {
            args.put("members", joinStations(members));
        }
        if (capacity > 0 || demand > 0) {
            args.put("capacity", capacity);
            args.put("demand", demand);
        }
        return new Detailed(new SharedPortConstraint(false, Set.of(), List.of(), capacity, demand,
                reason), args);
    }

    private static String joinPorts(Set<PortId> ports) {
        List<String> values = new ArrayList<>();
        for (PortId port : ports) {
            values.add(port.value());
        }
        values.sort(String::compareTo);
        return String.join(",", values);
    }

    private static String joinStations(Set<StationId> stations) {
        List<String> values = new ArrayList<>();
        for (StationId station : stations) {
            values.add(station.value());
        }
        values.sort(String::compareTo);
        return String.join(",", values);
    }

    private static long[] choose(long bestDemand, long bestCapacity, long[] candidate) {
        if (candidate == null) {
            return null;
        }
        if (candidate[0] == 0L && candidate[1] == 0L) {
            return null;
        }
        if (bestDemand < 0) {
            return candidate;
        }
        // Fixed-point-ish comparison of demand/capacity without floating point.
        long left = candidate[0] * Math.max(1L, bestCapacity);
        long right = bestDemand * Math.max(1L, candidate[1]);
        return left > right ? candidate : null;
    }

    private static int saturate(long value) {
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0L, value);
    }

    private static final class Demands {
        private final boolean needsItemIn;
        private final boolean needsFluidIn;
        private final boolean needsItemOut;
        private final boolean needsFluidOut;
        private final long itemInPerBatch;
        private final long fluidInPerBatch;
        private final long itemOutPerBatch;
        private final long fluidOutPerBatch;
        private final long energyPerBatch;
        private final int distinctInputs;
        private final Set<String> inputFluids;
        private final Set<String> outputFluids;

        private Demands(boolean needsItemIn, boolean needsFluidIn, boolean needsItemOut,
                boolean needsFluidOut, long itemInPerBatch, long fluidInPerBatch,
                long itemOutPerBatch, long fluidOutPerBatch, long energyPerBatch,
                int distinctInputs, Set<String> inputFluids, Set<String> outputFluids) {
            this.needsItemIn = needsItemIn;
            this.needsFluidIn = needsFluidIn;
            this.needsItemOut = needsItemOut;
            this.needsFluidOut = needsFluidOut;
            this.itemInPerBatch = itemInPerBatch;
            this.fluidInPerBatch = fluidInPerBatch;
            this.itemOutPerBatch = itemOutPerBatch;
            this.fluidOutPerBatch = fluidOutPerBatch;
            this.energyPerBatch = energyPerBatch;
            this.distinctInputs = distinctInputs;
            this.inputFluids = inputFluids;
            this.outputFluids = outputFluids;
        }

        private static Demands from(Recipe recipe) {
            boolean itemIn = false;
            boolean fluidIn = false;
            boolean itemOut = false;
            boolean fluidOut = false;
            long itemInMb = 0L;
            long fluidInMb = 0L;
            long itemOutMb = 0L;
            long fluidOutMb = 0L;
            Set<String> inputKeys = new TreeSet<>();
            Set<String> inputFluids = new TreeSet<>();
            Set<String> outputFluids = new TreeSet<>();
            for (Ingredient ingredient : recipe.inputs()) {
                boolean hasItems = !ingredient.anyOfItems().isEmpty();
                boolean hasFluids = !ingredient.anyOfFluids().isEmpty();
                itemIn |= hasItems;
                fluidIn |= hasFluids;
                for (com.gtnhrts.rts.api.resource.FluidKey fluid : ingredient.anyOfFluids()) {
                    inputFluids.add(fluid.fluidName());
                }
                if (ingredient.use() == IngredientUse.CONSUME) {
                    if (hasItems) {
                        itemInMb = safeAdd(itemInMb, ingredient.count());
                        for (ResourceKey key : ingredient.anyOfItems()) {
                            inputKeys.add(key.canonical());
                        }
                    }
                    if (hasFluids) {
                        fluidInMb = safeAdd(fluidInMb, ingredient.count());
                        for (ResourceKey key : ingredient.anyOfFluids()) {
                            inputKeys.add(key.canonical());
                        }
                    }
                }
            }
            for (OutputSpec output : recipe.outputs()) {
                if (output.item() != null) {
                    itemOut = true;
                    itemOutMb = safeAdd(itemOutMb, output.count());
                } else {
                    fluidOut = true;
                    fluidOutMb = safeAdd(fluidOutMb, output.count());
                    outputFluids.add(output.fluid().fluidName());
                }
            }
            FuelSpec fuel = recipe.fuel();
            if (fuel != null) {
                if (!fuel.anyOfItems().isEmpty()) {
                    itemIn = true;
                    itemInMb = safeAdd(itemInMb, fuel.minUnitsPerBatch());
                }
                if (!fuel.anyOfFluids().isEmpty()) {
                    fluidIn = true;
                    fluidInMb = safeAdd(fluidInMb, fuel.minUnitsPerBatch());
                    for (com.gtnhrts.rts.api.resource.FluidKey fluid : fuel.anyOfFluids()) {
                        inputFluids.add(fluid.fluidName());
                    }
                }
            }
            int tier = Math.min(9, Math.max(0, recipe.conditions().minTier()));
            long energy = MachineTierTable.euPerTick(tier);
            return new Demands(itemIn, fluidIn, itemOut, fluidOut, itemInMb, fluidInMb, itemOutMb,
                    fluidOutMb, energy, inputKeys.size(), inputFluids, outputFluids);
        }

        private static long safeAdd(long left, long right) {
            long sum = left + right;
            return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : sum;
        }
    }
}
