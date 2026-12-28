package com.gtnhrts.rts.ui.page.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Read-only alternative comparison supplied by the source; no local ranking or selection. */
public final class RecipeAlternativesView {
    public record Option(String recipeKey, String labelKey, boolean alternative,
            RecipeTreeState.Availability availability, List<String> factKeys) {
        public Option {
            if (recipeKey == null || recipeKey.isBlank()) throw new IllegalArgumentException("recipeKey required");
            Objects.requireNonNull(availability, "availability");
            factKeys = List.copyOf(Objects.requireNonNull(factKeys, "factKeys"));
        }
    }

    public record Comparison(String nodeKey, String productKey, List<Option> options, List<String> gapKeys) {
        public Comparison {
            options = List.copyOf(options);
            gapKeys = List.copyOf(gapKeys);
        }
    }

    public Comparison project(RecipeTreeState.Node node) {
        if (node == null) return new Comparison("", "", List.of(), List.of());
        List<Option> options = new ArrayList<>();
        for (RecipeTreeState.Alternative alt : node.alternatives()) {
            options.add(new Option(alt.recipeKey(), alt.labelKey(), alt.alternative(), alt.availability(),
                    alt.factKeys()));
        }
        return new Comparison(node.nodeKey(), node.productKey(), options, node.gapKeys());
    }

    /** Choice becomes highlighted only after command acceptance and fresh selection readback. */
    public RecipeActions.Outcome choose(RecipeActions actions, RecipeViewState state, RecipeTreeState.Node node,
            String recipeKey) {
        Objects.requireNonNull(actions, "actions");
        if (node == null || recipeKey == null || recipeKey.isBlank()) {
            return RecipeActions.Outcome.rejected("RTS-UI-003");
        }
        boolean belongs = node.recipeKeys().contains(recipeKey)
                || node.alternatives().stream().anyMatch(a -> a.recipeKey().equals(recipeKey));
        if (!belongs) return RecipeActions.Outcome.rejected("RTS-UI-003");
        return actions.selectNode(state, node.nodeKey(), recipeKey, recipeKey);
    }
}
