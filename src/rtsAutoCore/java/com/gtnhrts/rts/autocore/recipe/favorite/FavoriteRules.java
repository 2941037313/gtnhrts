package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Validation and small deterministic normalization helpers shared by the P077 pure model. */
final class FavoriteRules {

    static final String EXPORT_OWNER = "export";
    static final int CURRENT_FORMAT = 1;

    private FavoriteRules() {}

    static void require(boolean condition) {
        if (!condition) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
    }

    static String requireId(String id, int maxLength) {
        if (id == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (id.length() > maxLength || !id.matches("[a-z0-9][a-z0-9._-]*") || id.contains("..")) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        return id;
    }

    static String requireName(String name, int maxLength) {
        if (name == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (name.isBlank() || name.codePointCount(0, name.length()) > maxLength) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        for (int index = 0; index < name.length(); index++) {
            char ch = name.charAt(index);
            if (Character.isISOControl(ch)) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
        }
        return name;
    }

    static String requireBranch(String branchId) {
        if (branchId == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (branchId.length() > 64 || (!branchId.isEmpty()
                && !branchId.matches("[A-Za-z0-9][A-Za-z0-9._:/-]*"))) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        return branchId;
    }

    static String requireOwnerScope(String ownerScope) {
        if (ownerScope == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (ownerScope.isEmpty() || ownerScope.length() > 256 || ownerScope.contains("..")
                || !ownerScope.matches("[A-Za-z0-9][A-Za-z0-9/_.-]*")) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        return ownerScope;
    }

    static String requireTag(String tag, int maxLength) {
        if (tag == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (tag.isEmpty() || tag.length() > maxLength || !tag.matches("[a-z0-9][a-z0-9._-]*")
                || tag.contains("..")) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        return tag;
    }

    static List<String> copyTags(List<String> tags) {
        if (tags == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (tags.size() > 64) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String tag : tags) {
            sorted.add(requireTag(tag, 64));
        }
        return List.copyOf(sorted);
    }

    static ResourceKey requireTargetKey(ResourceKey key) {
        if (key == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (!(key instanceof ItemKey) && !(key instanceof FluidKey)) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        return key;
    }

    static Recipe canonicalRecipe(Recipe recipe) {
        if (recipe == null) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        Objects.requireNonNull(recipe.id(), "recipe.id");
        Objects.requireNonNull(recipe.kind(), "recipe.kind");
        Objects.requireNonNull(recipe.sourceId(), "recipe.sourceId");
        Objects.requireNonNull(recipe.machineGroup(), "recipe.machineGroup");
        Objects.requireNonNull(recipe.inputs(), "recipe.inputs");
        Objects.requireNonNull(recipe.outputs(), "recipe.outputs");
        Objects.requireNonNull(recipe.conditions(), "recipe.conditions");
        Objects.requireNonNull(recipe.flags(), "recipe.flags");
        if (recipe.sourceId().isEmpty() || recipe.machineGroup().isEmpty()
                || recipe.inputs().isEmpty() || recipe.outputs().isEmpty()) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        List<Ingredient> inputs = new ArrayList<>();
        for (Ingredient ingredient : recipe.inputs()) {
            Objects.requireNonNull(ingredient, "ingredient");
            inputs.add(new Ingredient(
                    sortedUniqueItems(ingredient.anyOfItems()),
                    sortedUniqueFluids(ingredient.anyOfFluids()),
                    ingredient.count(), ingredient.use(), ingredient.consumeChanceBp(),
                    ingredient.batchQuantum(), ingredient.toolUsesPerBatch()));
        }
        List<OutputSpec> outputs = new ArrayList<>();
        for (OutputSpec output : recipe.outputs()) {
            Objects.requireNonNull(output, "output");
            outputs.add(new OutputSpec(output.item(), output.fluid(), output.count(),
                    output.chanceBp(), output.role()));
        }
        RecipeConditions conditions = recipe.conditions();
        TreeSet<String> machineIds = new TreeSet<>(conditions.allowedMachineIds());
        List<ItemKey> controllers = sortedUniqueItems(conditions.controllerAnyOf());
        RecipeConditions canonicalConditions = new RecipeConditions(
                conditions.minTier(), conditions.requiredHeatK(), conditions.cleanroom(),
                conditions.requiredCircuit(), controllers, machineIds, conditions.requireFormedStructure(),
                conditions.requireMaintenance());
        FuelSpec fuel = recipe.fuel();
        FuelSpec canonicalFuel = null;
        if (fuel != null) {
            canonicalFuel = new FuelSpec(sortedUniqueItems(fuel.anyOfItems()),
                    sortedUniqueFluids(fuel.anyOfFluids()), fuel.minUnitsPerBatch(),
                    fuel.burnTicksPerUnit(), fuel.residualAllowed());
        }
        Set<RecipeFlag> flags = EnumSet.noneOf(RecipeFlag.class);
        for (RecipeFlag flag : recipe.flags()) {
            flags.add(Objects.requireNonNull(flag, "flag"));
        }
        return new Recipe(recipe.id(), recipe.sourceId(), recipe.kind(), recipe.machineGroup(),
                inputs, outputs, canonicalConditions, canonicalFuel, recipe.durationTicks(),
                java.util.Collections.unmodifiableSet(flags));
    }

    private static List<ItemKey> sortedUniqueItems(List<ItemKey> source) {
        Objects.requireNonNull(source, "items");
        java.util.TreeMap<String, ItemKey> byCanonical = new java.util.TreeMap<>();
        for (ItemKey key : source) {
            Objects.requireNonNull(key, "item key");
            byCanonical.putIfAbsent(key.canonical(), key);
        }
        return List.copyOf(byCanonical.values());
    }

    private static List<FluidKey> sortedUniqueFluids(List<FluidKey> source) {
        Objects.requireNonNull(source, "fluids");
        java.util.TreeMap<String, FluidKey> byCanonical = new java.util.TreeMap<>();
        for (FluidKey key : source) {
            Objects.requireNonNull(key, "fluid key");
            byCanonical.putIfAbsent(key.canonical(), key);
        }
        return List.copyOf(byCanonical.values());
    }

    static boolean producesTarget(Recipe recipe, ResourceKey target) {
        for (OutputSpec output : recipe.outputs()) {
            if (target.equals(output.item()) || target.equals(output.fluid())) {
                return true;
            }
        }
        return false;
    }

    static void requireWithinLimits(FavoriteEntry entry, FavoriteLimits limits) {
        if (entry.id().length() > limits.maxIdLength()
                || entry.name().codePointCount(0, entry.name().length()) > limits.maxNameLength()
                || entry.tags().size() > limits.maxTagsPerEntry()) {
            throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
        }
        for (String tag : entry.tags()) {
            if (tag.length() > limits.maxTagLength()) {
                throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
            }
        }
    }

    static String safeText(String text, int maxCodePoints) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int offset = 0; offset < text.length() && count < maxCodePoints;) {
            int cp = text.codePointAt(offset);
            offset += Character.charCount(cp);
            if (cp == '\n' || cp == '\r' || cp == '\t') {
                out.append(' ');
            } else if (!Character.isISOControl(cp)) {
                out.appendCodePoint(cp);
                count++;
            }
        }
        return out.toString();
    }

    static <T> List<T> copy(List<T> source) {
        Objects.requireNonNull(source, "list");
        List<T> copy = new ArrayList<>(source.size());
        for (T value : source) {
            copy.add(Objects.requireNonNull(value, "element"));
        }
        return List.copyOf(copy);
    }

    static <T> Set<T> copy(Set<T> source) {
        Objects.requireNonNull(source, "set");
        LinkedHashSet<T> copy = new LinkedHashSet<>();
        for (T value : source) {
            copy.add(Objects.requireNonNull(value, "element"));
        }
        return java.util.Collections.unmodifiableSet(copy);
    }
}
