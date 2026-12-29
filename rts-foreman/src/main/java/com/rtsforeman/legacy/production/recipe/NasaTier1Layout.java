package com.rtsforeman.legacy.production.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** GalaxySpace 一级 NASA 工作台：矩阵索引 1..21，0 是产物，不是容器的点击槽号。 */
public final class NasaTier1Layout {
    public static final String MACHINE_ID = "galacticraft:nasa_t1_workbench";
    public static final int INPUT_SLOTS = 21;

    private NasaTier1Layout() {}

    /** 同时生成逐槽执行布局及按同一物品和元数据合并的备料清单；无法完整表示的配方不交给执行器。 */
    public static RecipeStep toStep(ItemKey output, int outputCount, Map<Integer, ItemKey> slots) {
        if (output == null || output.meta == ItemKey.WILDCARD_META || outputCount <= 0 || slots == null) return null;
        for (Integer slot : slots.keySet()) {
            if (slot == null || slot < 1 || slot > INPUT_SLOTS) return null;
        }
        List<IngredientSpec> grid = new ArrayList<>(Collections.nCopies(INPUT_SLOTS, null));
        Map<ItemKey, Integer> totals = new LinkedHashMap<>();
        StringBuilder id = new StringBuilder("nasa:t1:").append(output.canonicalKey()).append(':').append(outputCount);
        for (int slot = 1; slot <= INPUT_SLOTS; slot++) {
            ItemKey item = slots.get(slot);
            if (item == null) continue;
            // 原生每个非空槽消耗一件；不把通配或流体误当作可安全点击的精确物品。
            if (item.meta == ItemKey.WILDCARD_META || item.isFluid() || item.isSmelteryFluid()) return null;
            grid.set(slot - 1, IngredientSpec.consumed(item, 1));
            totals.merge(item, 1, Integer::sum);
            id.append(';').append(slot).append('=').append(item.canonicalKey());
        }
        if (totals.isEmpty()) return null;
        List<IngredientSpec> inputs = new ArrayList<>(totals.size());
        for (Map.Entry<ItemKey, Integer> e : totals.entrySet()) inputs.add(IngredientSpec.consumed(e.getKey(), e.getValue()));
        return new RecipeStep(id.toString(), RecipeStep.Kind.NASA_T1_WORKBENCH, MACHINE_ID, 0, -1, 1,
                inputs, grid, true, output, outputCount, Collections.emptyList());
    }
}