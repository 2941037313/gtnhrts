package com.gtnhrts.dev;

import codechicken.nei.BookmarkPanel;
import codechicken.nei.FavoriteRecipes;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.recipe.Recipe.RecipeId;
import codechicken.nei.recipe.ShapedRecipeHandler;
import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.compat.nei.NeiPlanExport;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Unregistered bookmark panel and temporary in-memory favorites in the disposable development world. */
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

        var furnace = new ItemStack(Blocks.furnace);
        var queue = ProductionQueue.get();
        if (size <= before || !NEIClientConfig.favoritesEnabled() || FavoriteRecipes.hasManual()
                || queue.patternFor(product) != null) return;
        var card = grid.getBookmarkItem(before).recipeId;
        if (card == null) return;
        // NEI's setFavorite updates its in-memory revision. Never call save on the player's NEI panel.
        try {
            FavoriteRecipes.setFavorite(furnace, card);
            NeiFavoriteRecipes.tick();
            var choice = queue.patternFor(product);
            check.accept(choice != null && PinnedRecipeSpec.matchesExactRecipe(recipe, choice)
                            && queue.patternChoices().stream().anyMatch(p -> p.fromNei() && p.key().equals(product.canonicalKey())),
                    "Adding an NEI heart creates an automatic pattern for the exact furnace recipe");
            FavoriteRecipes.setFavorite(furnace, null);
            NeiFavoriteRecipes.tick();
            check.accept(queue.patternFor(product) == null, "Removing the NEI heart removes only the automatic pattern");
            FavoriteRecipes.setFavorite(furnace, card);
            NeiFavoriteRecipes.tick();
            check.accept(choice != null && queue.savePattern(product, choice), "Can keep an NEI pattern manually");
            FavoriteRecipes.setFavorite(furnace, null);
            NeiFavoriteRecipes.tick();
            check.accept(choice != null && choice.equals(queue.patternFor(product)),
                    "A manually saved pattern survives removing its NEI heart");
        } finally {
            FavoriteRecipes.setFavorite(furnace, null);
            NeiFavoriteRecipes.tick();
            String saved = queue.patternFor(product);
            if (saved != null) queue.removePattern(product.canonicalKey(), saved);
        }
        checkFavoriteBatch(check, furnace, card);
        if (cpw.mods.fml.common.Loader.isModLoaded("gregtech")) {
            checkAssemblerHeart(check);
            checkSplitMixerOutputs(check, log);
        }
    }

    /** Run only in the isolated Ender IO scenario. Keep the card's material choices for the actual order. */
    static String enderIoHeart(RecipeStep expected, BiConsumer<Boolean, String> check) {
        var queue = ProductionQueue.get();
        var target = expected.primaryOutput;
        String fallback = PinnedRecipeSpec.encodeIndexedChoice(expected);
        if (!NEIClientConfig.favoritesEnabled() || FavoriteRecipes.hasManual() || queue.patternFor(target) != null)
            return fallback;
        var icon = ItemKeyAdapter.toStack(target);
        for (var raw : codechicken.nei.recipe.GuiCraftingRecipe.craftinghandlers) {
            if (!expected.machineId.equals(RtsRecipeButton.resolveMachineId(raw))) continue;
            var handler = raw.getRecipeHandler("item", icon);
            if (handler == null) continue;
            for (int i = 0; i < handler.numRecipes(); i++) {
                var card = RecipeId.of(handler, i);
                if (card == null) continue;
                try {
                    FavoriteRecipes.setFavorite(icon, card);
                    NeiFavoriteRecipes.tick();
                    var pin = queue.patternFor(target);
                    if (pin == null || !PinnedRecipeSpec.matchesExactRecipe(expected, pin)) continue;
                    var narrowed = PinnedRecipeSpec.narrowStepToPinnedInputs(expected, pin);
                    check.accept(narrowed.enderIo() != null && narrowed.enderIo().equals(expected.enderIo()),
                            "NEI heart preserved inputs and slot layout for " + expected.machineId + " " + target);
                    return pin;
                } finally {
                    FavoriteRecipes.setFavorite(icon, null);
                    NeiFavoriteRecipes.tick();
                }
            }
        }
        check.accept(false, "No matching NEI heart for " + expected.machineId + " " + target);
        return fallback;
    }

    /** Use GT's real NEI card, including circuit and focused ingredients, without changing the user's favorites. */
    private static void checkSplitMixerOutputs(BiConsumer<Boolean, String> check, Consumer<String> log) {
        int tested = 0;
        for (var category : gregtech.api.recipe.RecipeMaps.mixerRecipes.getAssociatedCategories()) {
            var handler = new gregtech.nei.GTNEIDefaultHandler(category);
            String machine = RtsRecipeButton.resolveMachineId(handler);
            for (var card : handler.getCache()) {
                var recipe = card.mRecipe;
                if (recipe == null || !recipe.mEnabled || recipe.mHidden || recipe.mFakeRecipe
                        || recipe.mOutputs == null || recipe.mOutputs.length < 2 || recipe.mOutputs[0] == null) continue;
                var output = recipe.mOutputs[0];
                if (!"gt.bwMetaGenerateddust.102".equals(output.getUnlocalizedName())) continue;
                var target = ItemKeyAdapter.fromStack(output);
                int amount = 0;
                for (var stack : recipe.mOutputs) {
                    if (stack != null && target.equals(ItemKeyAdapter.fromStack(stack))) amount += stack.stackSize;
                }
                int expected = amount;
                handler.arecipes.clear();
                handler.arecipes.add(card);
                var ref = codechicken.nei.recipe.RecipeHandlerRef.of(handler, 0);
                var pin = RtsRecipeButton.resolvePinSpec(ref, machine, target, null);
                check.accept(expected > output.stackSize && pin != null && !pin.isBlank()
                                && InGameRecipeSource.get().findRecipesProducing(target).stream().anyMatch(step ->
                                machine.equals(step.machineId) && step.primaryOutputCount == expected
                                && step.extraOutputs.stream().noneMatch(extra -> target.equals(extra.item))
                                && PinnedRecipeSpec.matchesExactRecipe(step, pin)),
                        "NEI raw fluorophlogopite mixer card " + (++tested) + " selects the complete yield of " + expected);
            }
        }
        if (tested == 0) log.accept("No split raw fluorophlogopite mixer cards in this pack");
    }

    private static void checkAssemblerHeart(BiConsumer<Boolean, String> check) {
        var queue = ProductionQueue.get();
        var cable = gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.cableGt01,
                gregtech.api.enums.Materials.Copper, 1);
        var target = ItemKeyAdapter.fromStack(cable);
        if (target == null || queue.patternFor(target) != null) return;
        for (var raw : codechicken.nei.recipe.GuiCraftingRecipe.craftinghandlers) {
            if (!(raw instanceof gregtech.nei.GTNEIDefaultHandler base)
                    || !"gt.recipe.assembler".equals(base.getRecipeMap().unlocalizedName)) continue;
            var found = raw.getRecipeHandler("item", cable);
            if (!(found instanceof gregtech.nei.GTNEIDefaultHandler handler)) continue;
            for (int i = 0; i < handler.numRecipes(); i++) {
                if (!(handler.arecipes.get(i) instanceof gregtech.nei.GTNEIDefaultHandler.CachedDefaultRecipe card)
                        || card.mRecipe.mFluidInputs == null || java.util.Arrays.stream(card.mRecipe.mFluidInputs)
                        .noneMatch(f -> f != null && f.amount == 144 && "molten.rubber".equals(f.getFluid().getName()))) continue;
                try {
                    FavoriteRecipes.setFavorite(cable, RecipeId.of(handler, i));
                    NeiFavoriteRecipes.tick();
                    var pin = queue.patternFor(target);
                    check.accept(pin != null && InGameRecipeSource.get().findRecipesProducing(target).stream()
                                    .anyMatch(step -> "gt.recipe.assembler".equals(step.machineId)
                                            && PinnedRecipeSpec.matchesExactRecipe(step, pin)
                                            && step.inputs.stream().anyMatch(in -> in.count == 144
                                            && in.alternatives.stream().anyMatch(k -> "molten.rubber".equals(k.getFluidName())))),
                            "An assembler heart preserves the specific copper cable recipe with 144 L molten rubber");
                } finally {
                    FavoriteRecipes.setFavorite(cable, null);
                    NeiFavoriteRecipes.tick();
                }
                return;
            }
        }
        check.accept(false, "Found the copper cable assembler card in NEI");
    }

    private static void checkFavoriteBatch(BiConsumer<Boolean, String> check, ItemStack furnace, RecipeId card) {
        var queue = ProductionQueue.get();
        var product = ItemKeyAdapter.fromStack(furnace);
        var extra = new ArrayList<ItemStack>();
        try {
            FavoriteRecipes.setFavorite(furnace, card);
            var items = new ArrayList<ItemStack>();
            for (var block : List.of(Blocks.chest, Blocks.crafting_table, Blocks.ladder, Blocks.trapdoor, Blocks.torch)) {
                items.add(new ItemStack(block));
            }
            ItemKey pump = null, circuit = null;
            if (cpw.mods.fml.common.Loader.isModLoaded("gregtech")) {
                ItemStack lv = gregtech.api.enums.ItemList.Electric_Pump_LV.get(1);
                pump = ItemKeyAdapter.fromStack(lv);
                if (pump != null && queue.patternFor(pump) == null) items.add(lv);
                else pump = null;
                ItemKey programmed = ItemKey.of("gregtech:gt.integrated_circuit", 7);
                var stack = ItemKeyAdapter.toStack(programmed);
                if (stack != null && queue.patternFor(programmed) == null) {
                    circuit = programmed;
                    items.add(stack);
                }
            }
            for (var item : items) {
                if (queue.patternFor(ItemKeyAdapter.fromStack(item)) != null) continue;
                var handler = new ShapedRecipeHandler();
                handler.loadCraftingRecipes(item);
                if (handler.numRecipes() == 0) continue;
                RecipeId id = RecipeId.of(handler, 0);
                if (id == null) continue;
                extra.add(item);
                FavoriteRecipes.setFavorite(item, id);
            }
            NeiFavoriteRecipes.tick();
            check.accept(extra.size() >= 2 && queue.patternFor(product) == null,
                    "Scanning several NEI hearts does not publish an incomplete pattern library");
            for (int i = 0; i < extra.size(); i++) NeiFavoriteRecipes.tick();
            long total = queue.patternChoices().stream().filter(ProductionQueue.Pattern::fromNei).count();
            check.accept(total >= 3 && queue.patternFor(product) != null,
                    "The complete NEI recipe batch is visible together");
            if (pump != null) {
                String pin = queue.patternFor(pump);
                check.accept(pin != null && InGameRecipeSource.get().findRecipesProducing(pump).stream()
                                .anyMatch(step -> step.isCraftingRecipe() && PinnedRecipeSpec.matchesExactRecipe(step, pin)),
                        "An LV pump heart matches the tool variant even when variants share a recipe ID");
            }
            if (circuit != null) {
                String pin = queue.patternFor(circuit);
                ItemKey blank = ItemKey.of("gregtech:gt.integrated_circuit", 0);
                check.accept(pin != null && InGameRecipeSource.get().findRecipesProducing(circuit).stream()
                                .anyMatch(step -> step.isCraftingRecipe() && PinnedRecipeSpec.matchesExactRecipe(step, pin)
                                        && step.inputs.stream().anyMatch(in -> !in.nonConsumed && !in.isProgrammedCircuit
                                                && in.alternatives.equals(List.of(blank)))),
                        "A circuit #7 heart uses a blank circuit as its workbench input");
            }
            FavoriteRecipes.setFavorite(furnace, null);
            NeiFavoriteRecipes.tick();
            check.accept(queue.patternFor(product) == null && total - 1 ==
                            queue.patternChoices().stream().filter(ProductionQueue.Pattern::fromNei).count(),
                    "Removing one heart updates immediately while retaining other NEI patterns");
        } finally {
            FavoriteRecipes.setFavorite(furnace, null);
            for (var item : extra) FavoriteRecipes.setFavorite(item, null);
            NeiFavoriteRecipes.tick();
        }
    }

    private UiBookmarkChecks() {}
}
