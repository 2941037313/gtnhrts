package com.gtnhrts.rts.autocore.search;

import java.util.Objects;
import java.util.Set;

/** Normalized immutable query; text is capped at 128 chars and result limit at 200. */
public record SearchQuery(String text, Set<String> kinds, int limit, String exactKey, String modFilter) {
    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;
    public static final int MAX_TEXT = 128;

    public SearchQuery {
        text = text == null ? "" : SearchTokenizer.display(text);
        if (text.length() > MAX_TEXT) {
            throw new IllegalArgumentException("query text exceeds maximum length");
        }
        Objects.requireNonNull(kinds, "kinds");
        for (String kind : kinds) {
            if (!SearchRecord.KINDS.contains(kind)) {
                throw new IllegalArgumentException("unsupported query kind");
            }
        }
        kinds = Set.copyOf(kinds);
        if (limit <= 0 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be in [1, " + MAX_LIMIT + "]");
        }
        if (exactKey != null) {
            exactKey = exactKey.trim();
            if (exactKey.isEmpty()) {
                exactKey = null;
            } else if (exactKey.length() > 512) {
                throw new IllegalArgumentException("exactKey too long");
            }
        }
        if (modFilter != null) {
            modFilter = modFilter.trim().toLowerCase(java.util.Locale.ROOT);
            if (modFilter.isEmpty()) {
                modFilter = null;
            } else if (modFilter.length() > 64) {
                throw new IllegalArgumentException("modFilter too long");
            }
        }
    }

    public static SearchQuery of(String text) {
        return new SearchQuery(text, Set.of(), DEFAULT_LIMIT, null, null);
    }

    public static SearchQuery exact(String key) {
        return new SearchQuery("", Set.of(), DEFAULT_LIMIT, key, null);
    }

    public SearchQuery limited(int newLimit) {
        return new SearchQuery(text, kinds, newLimit, exactKey, modFilter);
    }
}
