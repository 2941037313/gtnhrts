package com.gtnhrts.dev;

import codechicken.nei.BookmarkPanel;
import com.gtnhrts.compat.nei.NeiPlanExport;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Deliberately use an unregistered, in-memory bookmark panel. No save files or favorites are touched. */
final class UiBookmarkChecks {
    static void run(BiConsumer<Boolean, String> check, Consumer<String> log) {
        var panel = new BookmarkPanel() {
            @Override public void save() {}
        };
        var export = new NeiPlanExport(() -> panel);
        var product = ItemKeyAdapter.fromStack(new ItemStack(Blocks.furnace));
        var stone = ItemKeyAdapter.fromStack(new ItemStack(Blocks.cobblestone));
        var water = ItemKey.fluid("water", "Water");
        var request = ProductionPlan.fail(product, 1, Map.of(), List.of(
                new ProductionPlan.MissingRequirement(stone, 130, ""),
                new ProductionPlan.MissingRequirement(water, 1250, "")), null, "");
        export.start(request, NeiPlanExport.Kind.MISSING, log);
        var grid = panel.getGrid();
        check.accept(grid.size() == 2, "Separate bookmarks for item and fluid");
        if (grid.size() == 2) {
            check.accept(grid.getBookmarkItem(0).getAmount() == 130, "Item bookmark preserves counts above 64");
            check.accept(grid.getBookmarkItem(1).getAmount() == 1250, "Fluid bookmark preserves exact litres");
        }
        export.start(request, NeiPlanExport.Kind.MISSING, log);
        check.accept(grid.size() == 2, "Exporting the same materials twice keeps one group");

        var recipe = InGameRecipeSource.get().findRecipesProducing(product).stream()
                .filter(step -> step.isCraftingRecipe() && step.primaryOutputCount == 1).findFirst().orElse(null);
        check.accept(recipe != null, "Recipe index contains a furnace recipe");
        if (recipe == null) return;
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 3, 3, Map.of(stone, 24), List.of());
        var plan = ProductionPlan.ok(product, 3, List.of(stage), Map.of(stone, 24), Map.of(stone, 24), null);
        int before = grid.size();
        export.start(plan, NeiPlanExport.Kind.RECIPES, log);
        int size = grid.size();
        check.accept(size > before && grid.getBookmarkItem(before).recipeId != null
                        && grid.getBookmarkItem(before).multiplier == 3,
                "Recipe bookmark includes its batch multiplier");
        export.start(plan, NeiPlanExport.Kind.RECIPES, log);
        check.accept(grid.size() == size, "Exporting the same recipe twice keeps one group");
    }

    private UiBookmarkChecks() {}
}
