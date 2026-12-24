package com.gtnhrts.rts.api.recipe;

import java.util.Objects;

/** Stable {@code namespace:path} recipe identity. */
public record RecipeId(String value) {

    public RecipeId {
        Objects.requireNonNull(value, "value");
        int separator = value.indexOf(':');
        if (separator <= 0 || separator == value.length() - 1 || value.indexOf(':', separator + 1) >= 0
                || value.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("recipe id must be namespace:path without whitespace");
        }
    }

    public static RecipeId parse(String text) {
        Objects.requireNonNull(text, "text");
        return new RecipeId(text);
    }

    public String canonical() {
        return value;
    }
}
