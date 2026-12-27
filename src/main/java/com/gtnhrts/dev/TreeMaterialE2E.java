package com.gtnhrts.dev;

import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** 用当前客户端的真实工作台配方试算两批订单，不向玩家队列或世界写入。 */
final class TreeMaterialE2E {
    private static final int BATCHES = 2;

    private TreeMaterialE2E() {}

    static void check(BiConsumer<Boolean, String> check) {
        ProductionQueue queue = ProductionQueue.get();
        long revision = queue.manualPinsRevision();
        var patterns = Map.copyOf(queue.patterns());
        var entries = List.copyOf(queue.getEntries());
        Sample sample = findSample();
        if (sample == null) {
            check.accept(false, "No indexed crafting recipe with interchangeable wood planks");
            return;
        }
        check.accept(true, "Loaded " + sample.step.primaryOutput + " " + sample.step.recipeId
                + (sample.logs ? " (planks and logs)" : " (planks only)") + " selected " + sample.selected);
        verify(sample, false, check);
        verify(sample, true, check);
        check.accept(queue.manualPinsRevision() == revision && patterns.equals(queue.patterns())
                        && entries.equals(queue.getEntries()),
                "Temporary material choices left saved patterns and the live queue unchanged");
    }

    private record Sample(RecipeStep step, boolean logs, Map<Integer, ItemKey> selected,
                          Map<ItemKey, Integer> expected, Map<Integer, ItemKey> oak) {}

    private static Sample findSample() {
        Sample fallback = null;
        for (Block result : List.of(Blocks.chest, Blocks.crafting_table, Blocks.bookshelf, Blocks.wooden_pressure_plate)) {
            ItemKey target = key(result, 0);
            for (RecipeStep step : InGameRecipeSource.get().enabledProductionRecipes(target)) {
                if (!step.isCraftingRecipe() || !target.equals(step.primaryOutput)) continue;
                Sample sample = selectWood(step);
                if (sample == null) continue;
                if (sample.logs) return sample;
                if (fallback == null) fallback = sample;
            }
        }
        return fallback;
    }

    private static Sample selectWood(RecipeStep step) {
        Map<Integer, ItemKey> selected = new LinkedHashMap<>();
        Map<ItemKey, Integer> expected = new LinkedHashMap<>();
        Map<Integer, ItemKey> oak = new LinkedHashMap<>();
        for (int i = 0; i < step.inputs.size(); i++) {
            IngredientSpec input = step.inputs.get(i);
            if (input.nonConsumed || input.isProgrammedCircuit) return null;
            ItemKey item = null;
            for (Block wood : List.of(Blocks.planks, Blocks.log)) {
                ItemKey original = key(wood, 0);
                if (!input.accepts(original)) continue;
                // 用不同树种分别固定木板与原木，避免两个槽位共享一个选择也能通过。
                ItemKey replacement = key(wood, wood == Blocks.planks ? 2 : 1);
                if (!input.accepts(replacement)) replacement = key(wood, wood == Blocks.planks ? 1 : 2);
                if (!input.accepts(replacement)) continue;
                selected.put(i, replacement);
                oak.put(i, original);
                item = replacement;
                break;
            }
            if (item == null) item = input.alternatives.stream()
                    .filter(k -> k.meta != ItemKey.WILDCARD_META).findFirst().orElse(null);
            if (item == null) return null;
            expected.merge(item, input.count * BATCHES, Integer::sum);
        }
        return oak.containsValue(key(Blocks.planks, 0))
                ? new Sample(step, oak.containsValue(key(Blocks.log, 0)), selected, expected, oak) : null;
    }

    private static ItemKey key(Block block, int meta) {
        return ItemKeyAdapter.fromStack(new ItemStack(block, 1, meta));
    }

    private static void verify(Sample sample, boolean allowOres, BiConsumer<Boolean, String> check) {
        String mode = allowOres ? "Ore substitution, non-oak stock only" : "Pinned wood with competing oak stock";
        RecipeStep step = sample.step;
        // 开启替代时让配方显示橡木，但库存只有其他树种，确保实际发生了替代。
        String pin = PinnedRecipeSpec.encodePatternChoice(step, allowOres ? sample.oak : sample.selected, allowOres);
        if (pin == null) {
            check.accept(false, mode + " could not encode the selected inputs");
            return;
        }
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        if (!allowOres) sample.oak.forEach((slot, item) ->
                stock.merge(item, step.inputs.get(slot).count * BATCHES, Integer::sum));
        stock.putAll(sample.expected);
        int count = step.primaryOutputCount * BATCHES;
        var order = new ProductionQueue.QueueEntry(step.primaryOutput, null, count);
        order.setRoutePin(step.primaryOutput, pin);
        var pins = ProductionQueue.get().getEffectivePinnedRecipes(order);
        String applied = pins.get(step.primaryOutput.canonicalKey());
        RecipeStep effective = PinnedRecipeSpec.narrowStepToPinnedInputs(step, applied);
        for (var entry : sample.selected.entrySet()) {
            int slot = entry.getKey();
            ItemKey chosen = entry.getValue();
            ItemKey oak = sample.oak.get(slot);
            IngredientSpec input = effective.inputs.get(slot);
            // 数量单独从未聚合的工作台格子核对，防止四个同类输入只还原其中一个。
            int cells = effective.craftingGrid.stream()
                    .filter(cell -> cell != null && cell.accepts(chosen) && cell.accepts(oak) == allowOres)
                    .mapToInt(cell -> cell.count).sum();
            check.accept(pin.equals(applied) && input.accepts(chosen) && input.accepts(oak) == allowOres
                            && cells * BATCHES == sample.expected.get(chosen),
                    mode + " restored " + cells + " crafting grid inputs for " + chosen);
        }
        var station = WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Workbench");
        ProductionPlan plan = ProductionPlanner.plan(step.primaryOutput, count, true, stock, List.of(station),
                InGameRecipeSource.get(), pins, null, null);
        if (!plan.success || plan.stages.size() != 1 || plan.rootTree == null) {
            check.accept(false, mode + " expected one crafting step, got " + plan.stages.size() + " " + plan.summary);
            return;
        }
        var stage = plan.stages.get(0);
        check.accept(stage.recipe.recipeId.equals(step.recipeId) && stage.batches == BATCHES
                        && stage.expectedOutputCount == count && sample.expected.equals(stage.consumedInputs)
                        && sample.expected.equals(plan.baseResourcesUsed),
                mode + " produced " + stage.expectedOutputCount + " directly from " + stage.consumedInputs
                        + " expected " + sample.expected);
        Map<ItemKey, Integer> leaves = new LinkedHashMap<>();
        for (RecipeTreeNode child : plan.rootTree.children) {
            if (child.recipe == null && child.fromStockCount == child.requiredCount && !child.missing)
                leaves.merge(child.item, child.fromStockCount, Integer::sum);
        }
        check.accept(leaves.equals(sample.expected), mode + " tree reports direct stock inputs " + leaves);
    }
}
