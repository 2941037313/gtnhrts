package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Observation;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The sole immutable input snapshot for planning. */
public record PlanRequest(
        PlanId requestId,
        long generation,
        long worldRevision,
        Goal goal,
        Map<ResourceKey, Integer> confirmedStock,
        Observation observation,
        RecipeCatalog catalog,
        List<Station> stations,
        PortTopology topology,
        PlanPolicy policy,
        PlanBudget budget) {

    public PlanRequest {
        Objects.requireNonNull(requestId, "requestId");
        requireNonNegative(generation, "generation");
        requireNonNegative(worldRevision, "worldRevision");
        Objects.requireNonNull(goal, "goal");
        confirmedStock = copyStock(confirmedStock);
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(catalog, "catalog");
        stations = List.copyOf(Objects.requireNonNull(stations, "stations"));
        Objects.requireNonNull(topology, "topology");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(budget, "budget");
    }

    private static Map<ResourceKey, Integer> copyStock(Map<ResourceKey, Integer> source) {
        Objects.requireNonNull(source, "confirmedStock");
        LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : source.entrySet()) {
            ResourceKey key = Objects.requireNonNull(entry.getKey(), "stock key");
            Integer amount = Objects.requireNonNull(entry.getValue(), "stock amount");
            if (amount < 0) {
                throw new IllegalArgumentException("confirmed stock must be >= 0");
            }
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
