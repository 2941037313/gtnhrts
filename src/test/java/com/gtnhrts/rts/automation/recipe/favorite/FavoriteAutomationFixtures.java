package com.gtnhrts.rts.automation.recipe.favorite;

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

final class FavoriteAutomationFixtures {

    static final ItemKey COPPER = ItemKey.of("ingotCopper", 0, "");
    static final ItemKey TIN = ItemKey.of("ingotTin", 0, "");
    static final ItemKey CIRCUIT = ItemKey.of("circuitBasic", 0, "");
    static final ItemKey WIRE = ItemKey.of("wireCopper", 0, "");
    static final FluidKey STEAM = FluidKey.of("steam", "");

    private FavoriteAutomationFixtures() {}

    static Recipe recipeA() {
        return recipe("gt:assembler/circuit_a", "assembler", 200, 10000, CIRCUIT);
    }

    static Recipe recipeAChance() {
        return recipe("gt:assembler/circuit_a", "assembler", 200, 8000, CIRCUIT);
    }

    static Recipe recipeB() {
        return recipe("gt:assembler/circuit_b", "assembler", 200, 10000, CIRCUIT);
    }

    static Recipe recipeWire() {
        return recipe("gt:assembler/wire_a", "assembler", 100, 10000, WIRE);
    }

    static Recipe recipeFluid() {
        return new Recipe(new RecipeId("gt:boiler/steam_a"), "gt", RecipeKind.MACHINE, "boiler",
                List.of(new Ingredient(List.of(COPPER), List.of(), 1, IngredientUse.CONSUME, 10000,
                        0, 0)),
                List.of(new OutputSpec(null, STEAM, 1000, 10000, OutputRole.PRIMARY)),
                new RecipeConditions(1, 300, false, -1, List.of(), Set.of("basic"), false, false),
                new FuelSpec(List.of(CIRCUIT), List.of(), 1, 20, false), 100, Set.of());
    }

    private static Recipe recipe(String id, String machineGroup, int duration, int chanceBp,
            ItemKey output) {
        return new Recipe(new RecipeId(id), "gt", RecipeKind.MACHINE, machineGroup,
                List.of(new Ingredient(List.of(TIN, COPPER), List.of(), 2, IngredientUse.CONSUME,
                        10000, 0, 0)),
                List.of(new OutputSpec(output, null, 1, chanceBp, OutputRole.PRIMARY)),
                new RecipeConditions(1, 300, false, -1, List.of(), Set.of("basic"), false, false),
                null, duration, Set.of());
    }

    static RecipeCatalog catalog(Recipe... recipes) {
        return new RecipeCatalog("automation-catalog", 3L, List.of(recipes), List.of());
    }

    static FavoriteEntry entry(String id, String name, Recipe recipe, FavoriteSelectionMode mode) {
        ResourceKey target = recipe.outputs().get(0).item() != null
                ? recipe.outputs().get(0).item() : recipe.outputs().get(0).fluid();
        return FavoriteEntry.create(id, name, target, recipe, "", mode, List.of("automation"),
                "global");
    }

    static PlanPolicy basePolicy() {
        return new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL,
                        CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), "v1");
    }
}
