package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Explicit per-row confirmations. Nothing is confirmed implicitly: a unique-equivalent rebind or
 * a changed recipe feature stays in needs-repair until its source index is listed in the matching
 * set by the caller.
 */
public record FavoriteImportOptions(
        Set<Integer> confirmedRebindIndices,
        Set<Integer> confirmedFieldChangeIndices) {

    public static final FavoriteImportOptions NONE = new FavoriteImportOptions(Set.of(), Set.of());

    public FavoriteImportOptions {
        confirmedRebindIndices = copy(confirmedRebindIndices, "confirmedRebindIndices");
        confirmedFieldChangeIndices = copy(confirmedFieldChangeIndices, "confirmedFieldChangeIndices");
    }

    private static Set<Integer> copy(Set<Integer> source, String name) {
        Objects.requireNonNull(source, name);
        TreeSet<Integer> sorted = new TreeSet<>();
        for (Integer index : source) {
            if (index == null || index < 0) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
            sorted.add(index);
        }
        return Collections.unmodifiableSet(sorted);
    }

    public boolean confirmsRebind(int sourceIndex) {
        return confirmedRebindIndices.contains(sourceIndex);
    }

    public boolean confirmsFieldChange(int sourceIndex) {
        return confirmedFieldChangeIndices.contains(sourceIndex);
    }

    public static FavoriteImportOptions confirmRebind(int sourceIndex) {
        return new FavoriteImportOptions(Set.of(sourceIndex), Set.of());
    }

    public static FavoriteImportOptions confirmFieldChange(int sourceIndex) {
        return new FavoriteImportOptions(Set.of(), Set.of(sourceIndex));
    }
}
