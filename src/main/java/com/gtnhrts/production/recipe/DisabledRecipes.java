package com.gtnhrts.production.recipe;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import com.gtnhrts.GtnhRtsMod;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** 每个世界一份不可变快照。后台规划只读，显示名和动态配方编号不参与匹配。 */
public final class DisabledRecipes {
    private static final Type FILE_TYPE = new TypeToken<Map<String, Entry>>() {}.getType();
    static final DisabledRecipes EMPTY = new DisabledRecipes(Collections.emptyMap());

    public static final class Entry {
        private final String output;
        public final String name;
        public final String machine;
        public final String ingredients;

        private Entry(RecipeStep recipe) {
            output = recipe.primaryOutput.canonicalKey();
            name = recipe.primaryOutput.displayName + " ×" + recipe.primaryOutputCount;
            machine = recipe.machineId;
            ingredients = PinnedRecipeSpec.buildSummaryHint(recipe);
        }
    }

    private final Map<String, Entry> bySignature;
    private final Set<String> outputs = new HashSet<>();

    private DisabledRecipes(Map<String, Entry> entries) {
        bySignature = Collections.unmodifiableMap(entries);
        for (Entry entry : entries.values()) outputs.add(entry.output);
    }

    public Map<String, Entry> entries() { return bySignature; }

    public boolean contains(RecipeStep recipe) {
        return !bySignature.isEmpty() && recipe != null && outputs.contains(recipe.primaryOutput.canonicalKey())
                && (bySignature.containsKey(recipe.successfulRouteSignature())
                || bySignature.containsKey(recipe.legacySignature())
                || recipe.beforeToolSplit() != null && contains(recipe.beforeToolSplit()));
    }

    DisabledRecipes disable(RecipeStep recipe) {
        if (contains(recipe)) return this;
        Map<String, Entry> next = new LinkedHashMap<>(bySignature);
        next.put(recipe.successfulRouteSignature(), new Entry(recipe));
        return new DisabledRecipes(next);
    }

    DisabledRecipes restore(String signature) {
        if (!bySignature.containsKey(signature)) return this;
        Map<String, Entry> next = new LinkedHashMap<>(bySignature);
        next.remove(signature);
        return next.isEmpty() ? EMPTY : new DisabledRecipes(next);
    }

    // 不改共享索引或手动钉选。只在命中时才复制候选列表。
    List<RecipeStep> enabled(List<RecipeStep> recipes) {
        if (bySignature.isEmpty() || recipes == null) return recipes;
        List<RecipeStep> result = null;
        for (int i = 0; i < recipes.size(); i++) {
            RecipeStep step = recipes.get(i);
            if (contains(step)) {
                if (result == null) result = new ArrayList<>(recipes.subList(0, i));
            } else if (result != null) result.add(step);
        }
        return result == null ? recipes : result;
    }

    Map<String, String> activePins(Map<String, String> pins) {
        if (pins == null || pins.isEmpty() || bySignature.isEmpty()) return pins;
        Map<String, String> result = null;
        for (Map.Entry<String, String> pin : pins.entrySet()) {
            if (pin.getValue() != null && bySignature.containsKey(PinnedRecipeSpec.recipeIdentityOf(pin.getValue()))) {
                if (result == null) result = new LinkedHashMap<>(pins);
                result.remove(pin.getKey());
            }
        }
        return result == null ? pins : Collections.unmodifiableMap(result);
    }

    IRecipeSource applyTo(IRecipeSource source) {
        if (bySignature.isEmpty() || source.disabledRecipes() == this) return source;
        return new IRecipeSource() {
            @Override public RecipeCostGraph costGraph(List<com.gtnhrts.world.WorldStation> stations) {
                return source.costGraph(stations);
            }

            @Override public List<RecipeStep> findRecipesProducing(ItemKey key) {
                return source.findRecipesProducing(key);
            }

            @Override public ReachabilityMap computeReachability(Map<ItemKey, Integer> initial,
                    List<com.gtnhrts.world.WorldStation> stations) {
                return source.computeReachability(initial, stations);
            }

            @Override public boolean hasOnlyRecoveryRecipes(ItemKey key) {
                return source.hasOnlyRecoveryRecipes(key);
            }

            @Override public ReachabilityMap computeMaterialReachability(Map<ItemKey, Integer> initial,
                    List<com.gtnhrts.world.WorldStation> stations) {
                return source.computeMaterialReachability(initial, stations);
            }

            @Override public RefillRoutes refillRoutes() { return source.refillRoutes(); }

            @Override public DisabledRecipes disabledRecipes() { return DisabledRecipes.this; }
        };
    }

    static DisabledRecipes load(File file) {
        if (file == null || !file.isFile()) return EMPTY;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            Map<String, Entry> entries = new Gson().fromJson(reader, FILE_TYPE);
            if (entries == null) return EMPTY;
            entries.values().removeIf(e -> e == null || e.output == null || e.name == null
                    || e.machine == null || e.ingredients == null);
            return new DisabledRecipes(entries);
        } catch (IOException | JsonParseException e) {
            GtnhRtsMod.LOG.warn("Could not read disabled recipes from {}", file, e);
            return EMPTY;
        }
    }

    void save(File file) {
        SuccessfulRecipeRoutes.writeJson(file, bySignature, FILE_TYPE);
    }
}
