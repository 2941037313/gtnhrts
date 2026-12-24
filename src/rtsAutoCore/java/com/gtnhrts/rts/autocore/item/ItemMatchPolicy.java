package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Stateless explicit-equivalence policy. Missing/throwing/null lookup evidence never falls back
 * to display names or fuzzy matching; it yields evidenceMissing and avoids guessing a match.
 */
public final class ItemMatchPolicy {

    public static final String EXACT_BASIS = "exact";
    public static final String RECIPE_BASIS = "recipe";
    public static final String ORE_BASIS = "ore";
    public static final String NONE_BASIS = "none";
    public static final String MISSING_BASIS = "evidence-missing";

    public static boolean executionAllowed(MatchMode mode) {
        return mode == MatchMode.EXACT;
    }

    public static boolean exact(ItemKey a, ItemKey b) {
        return Objects.equals(Objects.requireNonNull(a, "a"), Objects.requireNonNull(b, "b"));
    }

    public static MatchDecision match(ItemKey query, ItemKey candidate, MatchMode mode, EquivalenceLookup lookup) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(mode, "mode");
        if (mode == MatchMode.EXACT) {
            return exact(query, candidate) ? new MatchDecision(true, EXACT_BASIS, false)
                    : new MatchDecision(false, NONE_BASIS, false);
        }
        if (mode == MatchMode.RECIPE_EQUIVALENT && exact(query, candidate)) {
            return new MatchDecision(true, EXACT_BASIS, false);
        }
        if (lookup == null) {
            return new MatchDecision(false, MISSING_BASIS, true);
        }
        try {
            Set<String> queryOres = copy(lookup.oreNames(query));
            Set<String> candidateOres = copy(lookup.oreNames(candidate));
            if (queryOres == null || candidateOres == null) {
                return new MatchDecision(false, MISSING_BASIS, true);
            }
            if (mode == MatchMode.ORE_EQUIVALENT) {
                return intersects(queryOres, candidateOres) ? new MatchDecision(true, ORE_BASIS, false)
                        : new MatchDecision(false, NONE_BASIS, false);
            }
            Set<String> queryRecipes = copy(lookup.recipeGroups(query));
            Set<String> candidateRecipes = copy(lookup.recipeGroups(candidate));
            if (queryRecipes == null || candidateRecipes == null) {
                return new MatchDecision(false, MISSING_BASIS, true);
            }
            if (intersects(queryRecipes, candidateRecipes)) {
                return new MatchDecision(true, RECIPE_BASIS, false);
            }
            if (intersects(queryOres, candidateOres)) {
                return new MatchDecision(true, ORE_BASIS, false);
            }
            return new MatchDecision(false, NONE_BASIS, false);
        } catch (RuntimeException unavailable) {
            return new MatchDecision(false, MISSING_BASIS, true);
        }
    }

    private static Set<String> copy(Set<String> evidence) {
        if (evidence == null) {
            return null;
        }
        for (String entry : evidence) {
            if (entry == null) {
                return null;
            }
        }
        return Collections.unmodifiableSet(new HashSet<>(evidence));
    }

    private static boolean intersects(Set<String> left, Set<String> right) {
        for (String entry : left) {
            if (!entry.isEmpty() && right.contains(entry)) {
                return true;
            }
        }
        return false;
    }
}
