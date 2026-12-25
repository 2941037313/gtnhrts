package com.gtnhrts.rts.test.autocore.recipe.favorite;

import com.gtnhrts.rts.api.plan.CostTerm;
import com.gtnhrts.rts.api.plan.PlanMode;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FavoriteFixtures {

    static final ItemKey COPPER = ItemKey.of("ingotCopper", 0, "");
    static final ItemKey TIN = ItemKey.of("ingotTin", 0, "");
    static final ItemKey CIRCUIT = ItemKey.of("circuitBasic", 0, "");
    static final ItemKey WIRE = ItemKey.of("wireCopper", 0, "");
    static final FluidKey STEAM = FluidKey.of("steam", "");
    static final String OWNER = "global";

    private FavoriteFixtures() {}

    static PlanPolicy basePolicy(Map<ResourceKey, RecipeId> pins, boolean allowRecycle) {
        return new PlanPolicy(PlanMode.AUTO, pins, allowRecycle, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL,
                        CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID),
                "v1");
    }

    static Recipe recipeA() {
        return recipe("gt:assembler/circuit_a", "gt", "assembler", 200, 10000, 1, 1, false,
                Set.of(), CIRCUIT);
    }

    static Recipe recipeAChance() {
        return recipe("gt:assembler/circuit_a", "gt", "assembler", 200, 8000, 1, 1, false,
                Set.of(), CIRCUIT);
    }

    static Recipe recipeAManyChanges() {
        return recipe("gt:assembler/circuit_a", "gt", "advanced_assembler", 300, 7000, 1, 2, true,
                Set.of(), CIRCUIT);
    }

    static Recipe recipeBEquivalent() {
        return recipe("gt:assembler/circuit_b", "gt-alt", "assembler", 200, 10000, 1, 1, false,
                Set.of(), CIRCUIT);
    }

    static Recipe recipeCEquivalent() {
        return recipe("gt:assembler/circuit_c", "gt-other", "assembler", 200, 10000, 1, 1, false,
                Set.of(), CIRCUIT);
    }

    static Recipe recipeWire() {
        return recipe("gt:assembler/wire_a", "gt", "assembler", 100, 10000, 2, 1, false,
                Set.of(), WIRE);
    }

    static Recipe recipeChanceWire() {
        return recipe("gt:assembler/wire_chance", "gt", "assembler", 120, 7500, 1, 1, false,
                Set.of(), WIRE);
    }

    static Recipe recipeRecycle() {
        return recipe("gt:recycler/circuit_scrap", "gt", "recycler", 80, 10000, 1, 1, false,
                Set.of(RecipeFlag.RECYCLE), CIRCUIT);
    }

    static Recipe recipeFluid() {
        return new Recipe(new RecipeId("gt:boiler/steam_a"), "gt", RecipeKind.MACHINE, "boiler",
                List.of(new Ingredient(List.of(COPPER), List.of(), 1, IngredientUse.CONSUME, 10000,
                        0, 0)),
                List.of(new OutputSpec(null, STEAM, 1000, 10000, OutputRole.PRIMARY)),
                new RecipeConditions(1, 300, false, -1, List.of(), Set.of("basic"), false, false),
                new FuelSpec(List.of(CIRCUIT), List.of(), 1, 20, false), 100, Set.of());
    }

    static Recipe recipe(String id, String sourceId, String machineGroup, int duration,
            int outputChanceBp, int outputCount, int minTier, boolean cleanroom,
            Set<RecipeFlag> flags, ItemKey output) {
        return new Recipe(new RecipeId(id), sourceId, RecipeKind.MACHINE, machineGroup,
                List.of(new Ingredient(List.of(TIN, COPPER), List.of(), 2, IngredientUse.CONSUME,
                        10000, 0, 0),
                        new Ingredient(List.of(CIRCUIT), List.of(), 0, IngredientUse.CIRCUIT, 0, 0, 0),
                        new Ingredient(List.of(COPPER), List.of(), 0, IngredientUse.TOOL, 0, 0, 1),
                        new Ingredient(List.of(COPPER), List.of(), 0, IngredientUse.CATALYST, 0, 0, 0)),
                List.of(new OutputSpec(output, null, outputCount, outputChanceBp, OutputRole.PRIMARY)),
                new RecipeConditions(minTier, 300, cleanroom, -1, List.of(), Set.of("basic"), false,
                        false),
                new FuelSpec(List.of(CIRCUIT), List.of(), 1, 20, false), duration, flags);
    }

    static RecipeCatalog catalog(Recipe... recipes) {
        return new RecipeCatalog("test-catalog", 7L, List.of(recipes), List.of());
    }

    static FavoriteEntry entry(String id, String name, Recipe recipe, FavoriteSelectionMode mode) {
        return entry(id, name, recipe, mode, OWNER);
    }

    static FavoriteEntry entry(String id, String name, Recipe recipe, FavoriteSelectionMode mode,
            String ownerScope) {
        ResourceKey target = recipe.outputs().get(0).item() != null
                ? recipe.outputs().get(0).item() : recipe.outputs().get(0).fluid();
        return FavoriteEntry.create(id, name, target, recipe, "", mode,
                List.of("circuit", "early-game"), ownerScope);
    }
}
