package com.gtnhrts.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One input requirement of a recipe (may accept multiple OreDictionary alternatives or be a non-consumed tool/mold).
 */
public final class IngredientSpec {
    public final List<ItemKey> alternatives;
    public final int count;
    public final boolean nonConsumed;
    public final boolean isProgrammedCircuit;
    public final int circuitNumber;
    public final String label;

    public IngredientSpec(List<ItemKey> alternatives, int count, boolean nonConsumed,
                          boolean isProgrammedCircuit, int circuitNumber, String label) {
        this.alternatives = alternatives == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(alternatives));
        this.count = Math.max(0, count);
        this.nonConsumed = nonConsumed;
        this.isProgrammedCircuit = isProgrammedCircuit;
        this.circuitNumber = circuitNumber;
        this.label = (label != null && !label.isEmpty())
                ? label
                : (this.alternatives.isEmpty() ? "?" : this.alternatives.get(0).displayName);
    }

    public static IngredientSpec consumed(ItemKey key, int count) {
        return new IngredientSpec(Collections.singletonList(key), count, false, false, -1, key.displayName);
    }

    public static IngredientSpec consumedAny(List<ItemKey> alternatives, int count, String label) {
        return new IngredientSpec(alternatives, count, false, false, -1, label);
    }

    public static IngredientSpec tool(List<ItemKey> toolAlternatives, String label) {
        return new IngredientSpec(toolAlternatives, 1, true, false, -1, label);
    }

    public static IngredientSpec nonConsumedCatalyst(ItemKey catalyst) {
        return new IngredientSpec(Collections.singletonList(catalyst), 1, true, false, -1, catalyst.displayName);
    }

    public static IngredientSpec circuit(int configNumber) {
        return new IngredientSpec(Collections.emptyList(), 0, true, true, configNumber, "Circuit #" + configNumber);
    }

    public boolean accepts(ItemKey candidate) {
        if (candidate == null) return false;
        for (ItemKey alt : alternatives) {
            if (candidate.matches(alt)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        if (isProgrammedCircuit) return "Circuit #" + circuitNumber;
        return (nonConsumed ? "[Tool/Catalyst] " : count + "x ") + label;
    }
}
