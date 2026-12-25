package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Read-only request to the P059/P060 probability/tool/fuel stage seam. */
public record StagePassRequest(
        int stageIndex,
        Recipe recipe,
        int batches,
        int quantum,
        Map<ResourceKey, Integer> slotConsumed,
        List<ItemKey> tools,
        Optional<Station> station,
        PortTopology topology,
        Map<ResourceKey, Integer> confirmedStock,
        Map<ResourceKey, Integer> committed,
        PlanPolicy policy) {

    public StagePassRequest {
        if (stageIndex < 0 || batches <= 0 || quantum <= 0) {
            throw new IllegalArgumentException("stageIndex/batches/quantum invalid");
        }
        Objects.requireNonNull(recipe, "recipe");
        slotConsumed = copyAmounts(slotConsumed, "slotConsumed");
        Objects.requireNonNull(tools, "tools");
        tools = List.copyOf(tools);
        Objects.requireNonNull(station, "station");
        Objects.requireNonNull(topology, "topology");
        confirmedStock = copyAmounts(confirmedStock, "confirmedStock");
        committed = copyAmounts(committed, "committed");
        Objects.requireNonNull(policy, "policy");
    }

    private static Map<ResourceKey, Integer> copyAmounts(Map<ResourceKey, Integer> source,
            String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, ResourceKey> order = new TreeMap<>();
        for (ResourceKey key : source.keySet()) {
            order.put(Objects.requireNonNull(key, name + " key").canonical(), key);
        }
        LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
        for (ResourceKey key : order.values()) {
            Integer amount = Objects.requireNonNull(source.get(key), name + " amount");
            if (amount < 0) {
                throw new IllegalArgumentException(name + " amounts must be >= 0");
            }
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }
}
