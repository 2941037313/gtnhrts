package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** One immutable production stage with separate guaranteed and probabilistic outputs. */
public record PlanStage(
        int index,
        String stageId,
        RecipeId recipeId,
        int batches,
        Map<ResourceKey, Integer> consumed,
        Map<ResourceKey, Integer> guaranteedOutputs,
        Map<ResourceKey, Integer> chancedOutputs,
        List<ItemKey> tools,
        int toolUses,
        Optional<StationId> preferredStation,
        Set<PortId> requiredPorts,
        Set<StageFlag> flags) {

    public PlanStage {
        if (index < 0) {
            throw new IllegalArgumentException("index must be >= 0");
        }
        Objects.requireNonNull(stageId, "stageId");
        if (stageId.isEmpty()) {
            throw new IllegalArgumentException("stageId must not be empty");
        }
        Objects.requireNonNull(recipeId, "recipeId");
        if (batches <= 0) {
            throw new IllegalArgumentException("batches must be > 0");
        }
        consumed = copyAmounts(consumed, "consumed");
        guaranteedOutputs = copyAmounts(guaranteedOutputs, "guaranteedOutputs");
        chancedOutputs = copyAmounts(chancedOutputs, "chancedOutputs");
        tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
        if (toolUses < 0) {
            throw new IllegalArgumentException("toolUses must be >= 0");
        }
        Objects.requireNonNull(preferredStation, "preferredStation");
        requiredPorts = copyPorts(requiredPorts);
        flags = copyFlags(flags);
    }

    private static Map<ResourceKey, Integer> copyAmounts(
            Map<ResourceKey, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : source.entrySet()) {
            ResourceKey key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer amount = Objects.requireNonNull(entry.getValue(), name + " amount");
            if (amount < 0) {
                throw new IllegalArgumentException(name + " amounts must be >= 0");
            }
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Set<PortId> copyPorts(Set<PortId> source) {
        Objects.requireNonNull(source, "requiredPorts");
        LinkedHashSet<PortId> copy = new LinkedHashSet<>();
        for (PortId port : source) {
            copy.add(Objects.requireNonNull(port, "required port"));
        }
        return Collections.unmodifiableSet(copy);
    }

    private static Set<StageFlag> copyFlags(Set<StageFlag> source) {
        Objects.requireNonNull(source, "flags");
        LinkedHashSet<StageFlag> copy = new LinkedHashSet<>();
        for (StageFlag flag : source) {
            copy.add(Objects.requireNonNull(flag, "stage flag"));
        }
        return Collections.unmodifiableSet(copy);
    }
}
