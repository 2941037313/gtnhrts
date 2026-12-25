package com.gtnhrts.rts.autocore.recipe.favorite;

/** Deterministic per-row outcome of matching an imported favorite against catalog and existing data. */
public enum FavoriteMatchStatus {
    NEW,
    EXACT,
    NAME_ONLY,
    SAME_NAME_CONFLICT,
    SAME_ID_CONFLICT,
    EQUIVALENT_REBIND,
    FIELD_CHANGED,
    MULTIPLE_CANDIDATES,
    RECIPE_UNAVAILABLE,
    CORRUPT,
    INVALID,
    FORMAT_UNSUPPORTED,
    FORMAT_TOO_NEW,
    LIMIT_EXCEEDED;

    public boolean requiresConfirmation() {
        return this == EQUIVALENT_REBIND || this == FIELD_CHANGED;
    }

    public boolean rejected() {
        return this == CORRUPT || this == INVALID || this == FORMAT_UNSUPPORTED
                || this == FORMAT_TOO_NEW || this == LIMIT_EXCEEDED;
    }
}
