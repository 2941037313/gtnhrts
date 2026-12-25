package com.gtnhrts.rts.autocore.recipe.model;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public final class RecipeStableKeys {
    private RecipeStableKeys() { }

    public static String recipeKey(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(recipe.id(), "recipe.id");
        return recipe.id().canonical();
    }

    public static String ingredientKey(RecipeId recipeId, int index) {
        Objects.requireNonNull(recipeId, "recipeId");
        if (index < 0) throw new IllegalArgumentException("index must be >= 0");
        return recipeId.canonical() + "#in/" + index;
    }

    public static String outputKey(RecipeId recipeId, int index) {
        Objects.requireNonNull(recipeId, "recipeId");
        if (index < 0) throw new IllegalArgumentException("index must be >= 0");
        return recipeId.canonical() + "#out/" + index;
    }

    public static String contentKey(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        return sha256Hex(RecipeContentEncoder.encode(recipe));
    }

    public static String catalogKey(RecipeCatalog catalog) {
        Objects.requireNonNull(catalog, "catalog");
        List<Recipe> sorted = new ArrayList<>(catalog.recipes());
        sorted.sort(Comparator.comparing(RecipeStableKeys::recipeKey)
                .thenComparing(RecipeStableKeys::contentKey));
        StringBuilder payload = new StringBuilder();
        for (Recipe recipe : sorted) {
            payload.append(recipeKey(recipe)).append('\t').append(contentKey(recipe)).append('\n');
        }
        return catalog.catalogId() + "@" + catalog.revision() + "#" + sha256Hex(payload.toString());
    }

    static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            char[] digits = "0123456789abcdef".toCharArray();
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) {
                int value = b & 0xff;
                out.append(digits[value >>> 4]).append(digits[value & 0x0f]);
            }
            return out.toString();
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 unavailable", missing);
        }
    }
}
