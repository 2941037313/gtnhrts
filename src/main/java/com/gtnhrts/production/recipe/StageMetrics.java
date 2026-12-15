package com.gtnhrts.production.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.LinkedHashMap;
import java.util.Map;

final class StageMetrics {
    private StageMetrics() {}

    /** 将消耗单一流体超过 16,000L 的多批次阶段拆分为子块，使约 24 个通用流体单元即可胜任任意规模的生产。 */
    static final int MAX_FLUID_CHUNK_MB = 16000;
    /** 将重复的固体加工阶段合并为单次批量运行，单阶段最多合并 4 整组（256 个物品）。 */
    static final int MAX_SOLID_CONSOLIDATED_ITEMS = 256;
    /** 手工合成每趟最多带每种普通材料一组。不可堆叠的桶由专用分波规则处理。 */
    static int handCraftWaveBatches(RecipeStep recipe) {
        if (!recipe.isCraftingRecipe()) return Integer.MAX_VALUE;
        Map<ItemKey, Integer> perBatch = new LinkedHashMap<>();
        for (IngredientSpec input : recipe.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.isEmpty()) continue;
            ItemKey key = input.alternatives.get(0);
            if (!key.isFluid() && !key.isSmelteryFluid() && ProductionPlanner.estimateMaxStackSize(key) > 1)
                perBatch.merge(key, Math.max(1, input.count), Integer::sum);
        }
        int limit = Integer.MAX_VALUE;
        for (Map.Entry<ItemKey, Integer> entry : perBatch.entrySet()) {
            limit = Math.min(limit, Math.max(1, ProductionPlanner.estimateMaxStackSize(entry.getKey()) / entry.getValue()));
        }
        return limit;
    }

    /** 统计映射表中数值大于 0 的非流体实体物品键种类数。 */
    static int countDistinctSolidKeys(Map<ItemKey, Integer> map) {
        if (map == null || map.isEmpty()) return 0;
        int cnt = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            ItemKey k = e.getKey();
            if (k != null && e.getValue() != null && e.getValue() > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                cnt++;
            }
        }
        return cnt;
    }

    static int countCellItemInputs(RecipeStep step) {
        int c = 0;
        for (IngredientSpec in : step.inputs) {
            if (in.isProgrammedCircuit || in.alternatives.isEmpty()) continue;
            ItemKey k = in.alternatives.get(0);
            if (!k.isFluid()) {
                if (k.registryId != null && k.registryId.contains("#fluid=")) {
                    c++;
                    continue;
                }
                boolean hasCellOre = false;
                for (String tag : k.oreTags) {
                    if (tag != null && tag.startsWith("cell") && !tag.equalsIgnoreCase("cellEmpty")) {
                        hasCellOre = true;
                        break;
                    }
                }
                if (hasCellOre) {
                    c++;
                    continue;
                }
                String name = k.displayName != null ? k.displayName.toLowerCase() : "";
                if ((name.endsWith(" cell") || name.contains("cell ")) && !name.contains("empty")) {
                    c++;
                }
            }
        }
        return c;
    }

    static int countDistinctFluidInputs(RecipeStep step) {
        int c = 0;
        for (IngredientSpec in : step.inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                c++;
            }
        }
        return c;
    }

    static int countDistinctFluidOutputs(RecipeStep step) {
        if (step.actualFluidOutputSlots >= 0) {
            return step.actualFluidOutputSlots;
        }
        int c = step.primaryOutput.isFluid() ? 1 : 0;
        for (RecipeStep.ItemAmount ex : step.extraOutputs) {
            if (ex.item.isFluid()) c++;
        }
        return c;
    }

    static int countDistinctItemInputs(RecipeStep step) {
        int c = 0;
        for (IngredientSpec in : step.inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && !in.alternatives.get(0).isFluid()) {
                c++;
            }
        }
        // 焦炉满桶与单流体槽机器直灌配方在末尾额外追加的空桶/空单元仅留存于玩家背包用于点击输出流体槽取液，不占用机器物理固体输入槽位
        if (c > 0 && InGameRecipeSource.CokeOvenBucketPolicy.hasAppendedInventoryOnlyEmptyContainer(step.recipeId)) {
            c--;
        }
        return c;
    }

    static int countDistinctItemOutputs(RecipeStep step) {
        int c = step.primaryOutput.isFluid() ? 0 : 1;
        for (RecipeStep.ItemAmount ex : step.extraOutputs) {
            if (!ex.item.isFluid()) c++;
        }
        return c;
    }

    static long durationTicks(RecipeStep recipe, WorldStation station, int batches) {
        if (recipe == null) return 1L;
        int stationTier = station != null ? station.tier : recipe.minTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, recipe.minTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, recipe.durationTicks / divisor);
        return (long) perBatch * Math.max(1, batches);
    }
}
