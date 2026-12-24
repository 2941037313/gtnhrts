package com.gtnhrts.rts.api.machine;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Live machine capability reading with its evidence level. */
public record MachineCapability(
        int tier,
        int heatK,
        boolean cleanroom,
        Set<Integer> circuits,
        int itemInSlots,
        int itemOutSlots,
        int fluidInSlots,
        int fluidOutSlots,
        int fluidInCapMb,
        boolean powered,
        Set<String> recipeGroups,
        Evidence evidence) {

    public MachineCapability {
        requireNonNegative(tier, "tier");
        requireNonNegative(heatK, "heatK");
        circuits = copyCircuits(circuits);
        requireNonNegative(itemInSlots, "itemInSlots");
        requireNonNegative(itemOutSlots, "itemOutSlots");
        requireNonNegative(fluidInSlots, "fluidInSlots");
        requireNonNegative(fluidOutSlots, "fluidOutSlots");
        requireNonNegative(fluidInCapMb, "fluidInCapMb");
        recipeGroups = copyGroups(recipeGroups);
        Objects.requireNonNull(evidence, "evidence");
    }

    private static Set<Integer> copyCircuits(Set<Integer> source) {
        Objects.requireNonNull(source, "circuits");
        LinkedHashSet<Integer> copy = new LinkedHashSet<>();
        for (Integer circuit : source) {
            copy.add(Objects.requireNonNull(circuit, "circuit"));
        }
        return Collections.unmodifiableSet(copy);
    }

    private static Set<String> copyGroups(Set<String> source) {
        Objects.requireNonNull(source, "recipeGroups");
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String group : source) {
            String value = Objects.requireNonNull(group, "recipe group");
            if (value.isEmpty()) {
                throw new IllegalArgumentException("recipe group must not be empty");
            }
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
