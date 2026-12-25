package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.List;
import java.util.Objects;

/**
 * Immutable personal favorite. Checksum covers every field including {@code ownerScope}; the
 * canonical constructor verifies it, so an unverified entry cannot enter the pure model. The
 * owner scope is a C09 canonical scope key for local data and literally {@code "export"} only in
 * a transfer object.
 */
public record FavoriteEntry(
        String id,
        String name,
        ResourceKey targetKey,
        RecipeId recipeId,
        RecipeSelectionSnapshot selection,
        FavoriteSelectionMode selectionMode,
        List<String> tags,
        int formatVersion,
        String checksum,
        String ownerScope) {

    public static final int CURRENT_FORMAT_VERSION = FavoriteRules.CURRENT_FORMAT;

    public FavoriteEntry {
        id = FavoriteRules.requireId(id, 256);
        name = FavoriteRules.requireName(name, 512);
        targetKey = FavoriteRules.requireTargetKey(targetKey);
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(selectionMode, "selectionMode");
        tags = FavoriteRules.copyTags(tags);
        if (formatVersion > CURRENT_FORMAT_VERSION) {
            throw new FavoriteException(FavoriteCodes.FORMAT_TOO_NEW, FavoriteCodes.TOO_NEW_KEY);
        }
        if (formatVersion != CURRENT_FORMAT_VERSION) {
            throw new FavoriteException(FavoriteCodes.FORMAT_UNSUPPORTED,
                    FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        ownerScope = FavoriteRules.requireOwnerScope(ownerScope);
        if (!recipeId.equals(selection.recipe().id())) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (!FavoriteRules.producesTarget(selection.recipe(), targetKey)) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        Objects.requireNonNull(checksum, "checksum");
        String actual = FavoriteJson.entryChecksum(id, name, targetKey, recipeId, selection,
                selectionMode, tags, formatVersion, ownerScope);
        if (!actual.equals(checksum)) {
            throw new FavoriteException(FavoriteCodes.CORRUPT, FavoriteCodes.CORRUPT_KEY);
        }
    }

    public static FavoriteEntry create(String id, String name, ResourceKey targetKey,
            RecipeSelectionSnapshot selection, FavoriteSelectionMode selectionMode, List<String> tags,
            String ownerScope) {
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(selectionMode, "selectionMode");
        String normalizedName = FavoriteRules.requireName(name, 512);
        String normalizedId = FavoriteRules.requireId(id, 256);
        ResourceKey normalizedTarget = FavoriteRules.requireTargetKey(targetKey);
        List<String> normalizedTags = FavoriteRules.copyTags(tags);
        String normalizedOwner = FavoriteRules.requireOwnerScope(ownerScope);
        RecipeId recipeId = selection.recipe().id();
        if (!FavoriteRules.producesTarget(selection.recipe(), normalizedTarget)) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        String checksum = FavoriteJson.entryChecksum(normalizedId, normalizedName, normalizedTarget,
                recipeId, selection, selectionMode, normalizedTags, CURRENT_FORMAT_VERSION,
                normalizedOwner);
        return new FavoriteEntry(normalizedId, normalizedName, normalizedTarget, recipeId, selection,
                selectionMode, normalizedTags, CURRENT_FORMAT_VERSION, checksum, normalizedOwner);
    }

    public static FavoriteEntry create(String id, String name, ResourceKey targetKey, Recipe recipe,
            String branchId, FavoriteSelectionMode selectionMode, List<String> tags, String ownerScope) {
        return create(id, name, targetKey, new RecipeSelectionSnapshot(recipe, branchId),
                selectionMode, tags, ownerScope);
    }

    public Recipe recipe() {
        return selection.recipe();
    }

    public String featureKey() {
        return selection.featureKey();
    }

    public String semanticSignature() {
        return FavoriteJson.semanticSignature(this);
    }

    public FavoriteEntry withId(String newId) {
        return create(newId, name, targetKey, selection, selectionMode, tags, ownerScope);
    }

    public FavoriteEntry withName(String newName) {
        return create(id, newName, targetKey, selection, selectionMode, tags, ownerScope);
    }

    public FavoriteEntry withOwnerScope(String newOwnerScope) {
        return create(id, name, targetKey, selection, selectionMode, tags, newOwnerScope);
    }

    public FavoriteEntry withSelectionMode(FavoriteSelectionMode newMode) {
        return create(id, name, targetKey, selection, newMode, tags, ownerScope);
    }

    public FavoriteEntry withTags(List<String> newTags) {
        return create(id, name, targetKey, selection, selectionMode, newTags, ownerScope);
    }

    public FavoriteEntry withSelection(RecipeSelectionSnapshot newSelection) {
        return create(id, name, targetKey, newSelection, selectionMode, tags, ownerScope);
    }
}
