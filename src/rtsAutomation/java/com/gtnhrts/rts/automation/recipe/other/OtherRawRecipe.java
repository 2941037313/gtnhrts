package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.*;
import java.util.*;

public record OtherRawRecipe(String sourceId, String machineGroup, RecipeKind kind,
        List<OtherRawInput> inputs, List<OtherRawOutput> outputs, int durationTicks,
        RecipeConditions conditions, FuelSpec fuel, Set<RecipeFlag> flags,
        Map<String, String> layoutHints, String verification) {
    public static final String VERIFIED = "verified";
    public OtherRawRecipe {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId required");
        if (machineGroup == null || machineGroup.isBlank()) throw new IllegalArgumentException("machineGroup required");
        if (kind == null) throw new IllegalArgumentException("kind required");
        if (inputs == null) throw new IllegalArgumentException("inputs must not be null");
        inputs = List.copyOf(inputs);
        if (outputs == null) throw new IllegalArgumentException("outputs must not be null");
        outputs = List.copyOf(outputs);
        if (conditions == null) throw new IllegalArgumentException("conditions must not be null");
        if (flags == null) throw new IllegalArgumentException("flags must not be null");
        flags = Collections.unmodifiableSet(new LinkedHashSet<>(flags));
        if (layoutHints == null) throw new IllegalArgumentException("layoutHints must not be null");
        LinkedHashMap<String, String> hints = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : layoutHints.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                throw new IllegalArgumentException("layoutHints must not contain nulls");
            }
            hints.put(entry.getKey(), entry.getValue());
        }
        layoutHints = Collections.unmodifiableMap(hints);
        if (verification == null) throw new IllegalArgumentException("verification must not be null");
    }
}
