package com.gtnhrts.rts.api.recipe;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable normalized recipe value. */
public record Recipe(
        RecipeId id,
        String sourceId,
        RecipeKind kind,
        String machineGroup,
        List<Ingredient> inputs,
        List<OutputSpec> outputs,
        RecipeConditions conditions,
        FuelSpec fuel,
        int durationTicks,
        Set<RecipeFlag> flags) {

    public Recipe {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sourceId, "sourceId");
        if (sourceId.isEmpty()) {
            throw new IllegalArgumentException("sourceId must not be empty");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(machineGroup, "machineGroup");
        if (machineGroup.isEmpty()) {
            throw new IllegalArgumentException("machineGroup must not be empty");
        }
        inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs"));
        outputs = List.copyOf(Objects.requireNonNull(outputs, "outputs"));
        Objects.requireNonNull(conditions, "conditions");
        if (durationTicks < 0) {
            throw new IllegalArgumentException("durationTicks must be >= 0");
        }
        int primaryOutputs = 0;
        for (OutputSpec output : outputs) {
            if (output.role() == OutputRole.PRIMARY) {
                primaryOutputs++;
            }
        }
        if (primaryOutputs > 1) {
            throw new IllegalArgumentException("a recipe may have at most one PRIMARY output");
        }
        flags = copyFlags(flags);
    }

    private static Set<RecipeFlag> copyFlags(Set<RecipeFlag> source) {
        Objects.requireNonNull(source, "flags");
        LinkedHashSet<RecipeFlag> copy = new LinkedHashSet<>();
        for (RecipeFlag flag : source) {
            copy.add(Objects.requireNonNull(flag, "flag"));
        }
        return Collections.unmodifiableSet(copy);
    }
}
