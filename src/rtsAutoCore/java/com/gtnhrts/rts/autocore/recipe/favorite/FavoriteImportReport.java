package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.List;
import java.util.Objects;

/**
 * Summary counters are disjoint: accepted + needsRepair + skipped + rejected = items.size().
 * {@code rebound} is a subset of accepted resolved through a confirmed unique-equivalent rebind.
 */
public record FavoriteImportReport(
        int accepted,
        int rebound,
        int needsRepair,
        int skipped,
        int rejected,
        List<FavoriteDiff> diffs,
        List<FavoriteImportItem> items,
        String code,
        String messageKey) {

    public FavoriteImportReport {
        if (accepted < 0 || rebound < 0 || rebound > accepted || needsRepair < 0 || skipped < 0
                || rejected < 0) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        diffs = List.copyOf(Objects.requireNonNull(diffs, "diffs"));
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        if (accepted + needsRepair + skipped + rejected != items.size()) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
    }

    public int total() {
        return items.size();
    }
}
