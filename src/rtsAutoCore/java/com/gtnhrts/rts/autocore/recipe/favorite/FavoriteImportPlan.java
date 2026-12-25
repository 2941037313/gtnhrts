package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.Objects;

/** Pure import preview/application plan: committing it only ever adds entries to {@code before}. */
public record FavoriteImportPlan(FavoriteList before, FavoriteList after, FavoriteImportReport report) {

    public FavoriteImportPlan {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        Objects.requireNonNull(report, "report");
        if (after.size() < before.size()) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
    }

    public boolean needsWrite() {
        return !before.equals(after);
    }

    public int additions() {
        return after.size() - before.size();
    }
}
