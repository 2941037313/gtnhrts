package com.gtnhrts.rts.autocore.recipe.favorite;

/**
 * Bounded model limits. {@code maxBytes} is shared by export, import and the stored list payload;
 * P009 still adds its own envelope/file limits around the payload.
 */
public record FavoriteLimits(
        int maxEntries,
        int maxIdLength,
        int maxNameLength,
        int maxTagLength,
        int maxTagsPerEntry,
        int maxBytes) {

    public static final int DEFAULT_MAX_ENTRIES = 1024;
    public static final int DEFAULT_MAX_ID = 64;
    public static final int DEFAULT_MAX_NAME = 64;
    public static final int DEFAULT_MAX_TAG = 32;
    public static final int DEFAULT_MAX_TAGS = 16;
    public static final int DEFAULT_MAX_BYTES = 1_048_576;

    public static final FavoriteLimits DEFAULT = new FavoriteLimits(
            DEFAULT_MAX_ENTRIES, DEFAULT_MAX_ID, DEFAULT_MAX_NAME, DEFAULT_MAX_TAG, DEFAULT_MAX_TAGS,
            DEFAULT_MAX_BYTES);

    public FavoriteLimits {
        if (maxEntries < 1 || maxEntries > 10_000) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (maxIdLength < 8 || maxIdLength > 256 || maxNameLength < 8 || maxNameLength > 512
                || maxTagLength < 4 || maxTagLength > 128 || maxTagsPerEntry < 0 || maxTagsPerEntry > 256) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (maxBytes < 4096 || maxBytes > 16 * 1024 * 1024) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
    }
}
