package com.gtnhrts.rts.ui.compat.nei;

import java.util.Objects;

/**
 * One NEI-originated item, fluid, recipe or quantity entry. Keys are opaque stable identities owned
 * by the R2 side; display names are never identities. This type is a read-only value and never
 * represents ownership, stock or a queued task.
 */
public record NeiEntry(Kind kind, String key, String name, String recipeKey, long quantity) {

    public enum Kind {
        ITEM("item"),
        FLUID("fluid"),
        RECIPE("recipe"),
        QUANTITY("quantity");

        private final String wire;

        Kind(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }
    }

    public NeiEntry {
        Objects.requireNonNull(kind, "kind");
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("entry key required");
        }
        if (key.length() > 512) {
            throw new IllegalArgumentException("entry key too long");
        }
        name = name == null ? "" : name;
        recipeKey = recipeKey == null ? "" : recipeKey;
        if (quantity < 0L) {
            throw new IllegalArgumentException("quantity must not be negative");
        }
    }

    public static NeiEntry item(String key, String name, long quantity) {
        return new NeiEntry(Kind.ITEM, key, name, "", quantity);
    }

    public static NeiEntry fluid(String key, String name, long quantity) {
        return new NeiEntry(Kind.FLUID, key, name, "", quantity);
    }

    public static NeiEntry recipe(String recipeKey, String name) {
        return new NeiEntry(Kind.RECIPE, recipeKey, name, recipeKey, 1L);
    }

    /** True for kinds that the R2 search page can accept. Quantity is not a searchable object. */
    public boolean searchable() {
        return kind == Kind.ITEM || kind == Kind.FLUID || kind == Kind.RECIPE;
    }

    /** Identity used by favorites compatibility; ignores display text and quantity. */
    public String signature() {
        return kind.wire() + "|" + recipeKey;
    }
}
