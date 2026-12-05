package com.gtnhrts.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One input requirement of a recipe (may accept multiple OreDictionary alternatives or be a non-consumed tool/mold).
 */
public final class IngredientSpec {
    public static final int INDEXED_LOOKUP_THRESHOLD = 4;

    public final List<ItemKey> alternatives;
    public final int count;
    public final boolean nonConsumed;
    public final boolean isProgrammedCircuit;
    public final int circuitNumber;
    public final String label;

    private final Set<String> indexedRegistryIds;
    private final Set<ItemKey> exactAlternatives;
    private final Set<String> wildcardRegistryIds;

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
                : (this.alternatives.isEmpty() || this.alternatives.get(0) == null ? "?" : this.alternatives.get(0).displayName);

        if (this.alternatives.size() >= INDEXED_LOOKUP_THRESHOLD) {
            int cap = Math.max(8, (int) (this.alternatives.size() / 0.75f) + 1);
            Set<String> regIds = new HashSet<>();
            Set<ItemKey> exactSet = new HashSet<>(cap);
            Set<String> wildcardRegs = null;
            for (ItemKey alt : this.alternatives) {
                if (alt == null) continue;
                regIds.add(alt.registryId);
                exactSet.add(alt);
                if (alt.meta == ItemKey.WILDCARD_META) {
                    if (wildcardRegs == null) {
                        wildcardRegs = new HashSet<>();
                    }
                    wildcardRegs.add(alt.registryId);
                }
            }
            this.indexedRegistryIds = regIds;
            this.exactAlternatives = exactSet;
            this.wildcardRegistryIds = wildcardRegs != null ? wildcardRegs : Collections.emptySet();
        } else {
            this.indexedRegistryIds = null;
            this.exactAlternatives = null;
            this.wildcardRegistryIds = null;
        }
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

    /** Returns true when this ingredient uses O(1) hash-indexed lookup ({@code alternatives.size() >= 4}). */
    public boolean isIndexedLookup() {
        return indexedRegistryIds != null;
    }

    public boolean accepts(ItemKey candidate) {
        if (candidate == null) return false;
        if (indexedRegistryIds != null) {
            if (!indexedRegistryIds.contains(candidate.registryId)) {
                return false;
            }
            if (candidate.meta == ItemKey.WILDCARD_META) {
                return true;
            }
            return exactAlternatives.contains(candidate)
                    || (!wildcardRegistryIds.isEmpty() && wildcardRegistryIds.contains(candidate.registryId));
        }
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
