package com.gtnhrts.rts.api.recipe;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Machine, environment and controller requirements for executing a recipe. */
public record RecipeConditions(
        int minTier,
        int requiredHeatK,
        boolean cleanroom,
        int requiredCircuit,
        List<ItemKey> controllerAnyOf,
        Set<String> allowedMachineIds,
        boolean requireFormedStructure,
        boolean requireMaintenance) {

    public RecipeConditions {
        if (minTier < 0) {
            throw new IllegalArgumentException("minTier must be >= 0");
        }
        if (requiredHeatK < 0) {
            throw new IllegalArgumentException("requiredHeatK must be >= 0");
        }
        if (requiredCircuit < -1) {
            throw new IllegalArgumentException("requiredCircuit must be >= -1");
        }
        controllerAnyOf = List.copyOf(Objects.requireNonNull(controllerAnyOf, "controllerAnyOf"));
        allowedMachineIds = copyIds(allowedMachineIds);
    }

    private static Set<String> copyIds(Set<String> source) {
        Objects.requireNonNull(source, "allowedMachineIds");
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String id : source) {
            String value = Objects.requireNonNull(id, "machine id");
            if (value.isEmpty()) {
                throw new IllegalArgumentException("machine id must not be empty");
            }
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }
}
