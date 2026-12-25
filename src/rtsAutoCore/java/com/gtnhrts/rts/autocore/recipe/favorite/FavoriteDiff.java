package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.Objects;

/** One bounded field-level difference. Values are safe summaries, never raw private payloads. */
public record FavoriteDiff(int sourceIndex, String field, String before, String after) {

    public FavoriteDiff {
        if (sourceIndex < -1) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        if (field.isEmpty() || field.length() > 160) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
    }

    public FavoriteDiff withSourceIndex(int index) {
        return new FavoriteDiff(index, field, before, after);
    }
}
