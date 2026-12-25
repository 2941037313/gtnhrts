package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Rules read with the paper, not a game-global table. The only solver profile is explicit;
 * a different profile is unsupported. Incomplete evidence is represented by
 * {@code evidenceComplete=false} and can only produce NO_PROOF, never a guessed plan.
 */
public record ResearchRules(String profile, boolean evidenceComplete, Set<String> knownAspects,
        Set<AspectCompatibility> compatibility, List<AspectRecipe> recipes) {
    public static final String SUPPORTED_PROFILE = "thaum-neutral-connect-combine-v1";

    public ResearchRules {
        profile = ResearchIds.text(profile, "profile", 96);
        Objects.requireNonNull(knownAspects, "knownAspects");
        Objects.requireNonNull(compatibility, "compatibility");
        Objects.requireNonNull(recipes, "recipes");
        List<String> sortedAspects = new ArrayList<>();
        for (String aspect : knownAspects) sortedAspects.add(ResearchIds.aspect(aspect, "known aspect"));
        Collections.sort(sortedAspects);
        Set<String> knownCopy = Collections.unmodifiableSet(new LinkedHashSet<>(sortedAspects));
        List<AspectCompatibility> sortedCompat = new ArrayList<>();
        for (AspectCompatibility pair : compatibility) {
            Objects.requireNonNull(pair, "compatibility entry");
            if (!knownCopy.contains(pair.first()) || !knownCopy.contains(pair.second()))
                throw new IllegalArgumentException("compatibility mentions an unknown aspect");
            sortedCompat.add(pair);
        }
        Collections.sort(sortedCompat);
        List<AspectRecipe> sortedRecipes = new ArrayList<>();
        Set<AspectRecipe> uniqueRecipes = new LinkedHashSet<>();
        for (AspectRecipe recipe : recipes) {
            Objects.requireNonNull(recipe, "recipe");
            if (!knownCopy.contains(recipe.result()) || !knownCopy.contains(recipe.first()) || !knownCopy.contains(recipe.second()))
                throw new IllegalArgumentException("recipe mentions an unknown aspect");
            uniqueRecipes.add(recipe);
        }
        sortedRecipes.addAll(uniqueRecipes);
        Collections.sort(sortedRecipes);
        knownAspects = knownCopy;
        compatibility = Collections.unmodifiableSet(new LinkedHashSet<>(sortedCompat));
        recipes = Collections.unmodifiableList(new ArrayList<>(sortedRecipes));
    }

    public boolean known(String aspect) { return aspect != null && knownAspects.contains(aspect); }

    public boolean compatible(String left, String right) {
        if (left == null || right == null) return false;
        return compatibility.contains(new AspectCompatibility(left, right));
    }
}
