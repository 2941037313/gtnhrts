package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.Objects;
import java.util.Set;

/** Deterministic suffix allocation for imported/local favorites that must both be retained. */
public final class FavoriteNaming {

    private FavoriteNaming() {}

    public static String uniqueId(String base, Set<String> used, int maxLength) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(used, "used");
        for (int number = 2; number < 100_000; number++) {
            String suffix = "-" + number;
            int keep = Math.max(1, maxLength - suffix.length());
            String prefix = base.length() > keep ? base.substring(0, keep) : base;
            String candidate = prefix + suffix;
            if (!used.contains(candidate)) {
                return candidate;
            }
        }
        throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
    }

    public static String uniqueName(String base, Set<String> used, int maxLength) {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(used, "used");
        int basePoints = base.codePointCount(0, base.length());
        for (int number = 2; number < 100_000; number++) {
            String suffix = " (" + number + ")";
            int suffixPoints = suffix.codePointCount(0, suffix.length());
            int keep = Math.max(0, maxLength - suffixPoints);
            String prefix;
            if (basePoints <= keep) {
                prefix = base;
            } else {
                prefix = base.substring(0, base.offsetByCodePoints(0, keep));
            }
            String candidate = prefix + suffix;
            if (!used.contains(candidate)) {
                return candidate;
            }
        }
        throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
    }
}
