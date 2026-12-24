package com.gtnhrts.rts.api.machine;

import com.gtnhrts.rts.api.recipe.RecipeKind;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Static machine capabilities published by a machine catalog. */
public record MachineSpec(
        String machineId,
        String machineGroup,
        Set<RecipeKind> recipeKinds,
        int maxTier,
        int maxHeatK,
        boolean cleanroomCapable,
        boolean circuitCapable,
        int itemInSlots,
        int itemOutSlots,
        int fluidInSlots,
        int fluidOutSlots,
        int fluidInCapMb,
        int fluidOutCapMb) {

    public MachineSpec {
        Objects.requireNonNull(machineId, "machineId");
        if (machineId.isEmpty()) {
            throw new IllegalArgumentException("machineId must not be empty");
        }
        Objects.requireNonNull(machineGroup, "machineGroup");
        if (machineGroup.isEmpty()) {
            throw new IllegalArgumentException("machineGroup must not be empty");
        }
        recipeKinds = copyKinds(recipeKinds);
        if (recipeKinds.isEmpty()) {
            throw new IllegalArgumentException("recipeKinds must not be empty");
        }
        requireNonNegative(maxTier, "maxTier");
        requireNonNegative(maxHeatK, "maxHeatK");
        requireNonNegative(itemInSlots, "itemInSlots");
        requireNonNegative(itemOutSlots, "itemOutSlots");
        requireNonNegative(fluidInSlots, "fluidInSlots");
        requireNonNegative(fluidOutSlots, "fluidOutSlots");
        requireNonNegative(fluidInCapMb, "fluidInCapMb");
        requireNonNegative(fluidOutCapMb, "fluidOutCapMb");
    }

    private static Set<RecipeKind> copyKinds(Set<RecipeKind> source) {
        Objects.requireNonNull(source, "recipeKinds");
        LinkedHashSet<RecipeKind> copy = new LinkedHashSet<>();
        for (RecipeKind kind : source) {
            copy.add(Objects.requireNonNull(kind, "recipe kind"));
        }
        return Collections.unmodifiableSet(copy);
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
