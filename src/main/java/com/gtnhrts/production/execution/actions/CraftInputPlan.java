package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;

import java.util.List;

/** 将规划器选定的实物总数分配回九宫格。每个格子可以在不同批次使用不同的矿辞变体。 */
final class CraftInputPlan {
    record Wave(IngredientSpec[] pattern, int batches, boolean choices) {}

    private final IngredientSpec[] slots;
    private final List<ItemKey> materials;
    private final int[] available;
    private final int[][] assigned;
    private final int batches;
    private boolean choices;

    static CraftInputPlan create(PlannedStage stage, int size) {
        IngredientSpec[] slots = RecipeStep.GridLayoutPolicy.resolveTargetPattern(
                stage.recipe.craftingGrid, stage.recipe.inputs, stage.recipe.shaped, size);
        if (slots == null) return null;
        CraftInputPlan plan = new CraftInputPlan(stage, slots);
        return plan.assign(stage) ? plan : null;
    }

    private CraftInputPlan(PlannedStage stage, IngredientSpec[] slots) {
        this.slots = slots;
        this.batches = stage.batches;
        materials = List.copyOf(stage.consumedInputs.keySet());
        available = new int[materials.size()];
        for (int i = 0; i < materials.size(); i++) available[i] = stage.consumedInputs.get(materials.get(i));
        assigned = new int[slots.length][materials.size()];
    }

    private boolean assign(PlannedStage stage) {
        boolean flexible = false;
        for (int i = 0; i < slots.length; i++) {
            IngredientSpec spec = slots[i];
            if (spec == null) continue;
            if (!spec.nonConsumed) {
                flexible |= spec.hasMaterialChoice();
                continue;
            }
            if (!stage.requiredTools.isEmpty()) {
                var permitted = stage.requiredTools.stream().filter(spec::accepts).toList();
                if (permitted.isEmpty()) return false;
                if (!permitted.equals(spec.alternatives)) {
                    slots[i] = IngredientSpec.tool(permitted, spec.label);
                    choices = true;
                }
            }
        }
        if (!flexible) return true;
        choices = true;
        // 先填任意可行项。后面的格子只能用某一种材料时，可沿已有的分配把前面的格子换成别的材料。
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] == null || slots[i].nonConsumed) continue;
            int remaining = batches;
            while (remaining > 0) {
                int moved = assignTo(i, remaining, new boolean[slots.length], new boolean[materials.size()]);
                if (moved <= 0) return false;
                remaining -= moved;
            }
        }
        return true;
    }

    /** 每次至少耗尽一条边的可用量，递归只经过不同的工作格，最多九层。 */
    private int assignTo(int slot, int wanted, boolean[] seenSlots, boolean[] seenKeys) {
        seenSlots[slot] = true;
        for (int pass = 0; pass < 2; pass++) {
            for (int key = 0; key < materials.size(); key++) {
                if (seenKeys[key] || !slots[slot].accepts(materials.get(key))) continue;
                if (pass == 0 && available[key] > 0) {
                    int moved = Math.min(wanted, available[key]);
                    assigned[slot][key] += moved;
                    available[key] -= moved;
                    return moved;
                }
                if (pass == 0) continue;
                seenKeys[key] = true;
                for (int prior = 0; prior < slots.length; prior++) {
                    if (seenSlots[prior] || assigned[prior][key] == 0) continue;
                    int moved = assignTo(prior, Math.min(wanted, assigned[prior][key]), seenSlots, seenKeys);
                    if (moved == 0) continue;
                    assigned[prior][key] -= moved;
                    assigned[slot][key] += moved;
                    return moved;
                }
            }
        }
        return 0;
    }

    /** 以已确认的批数定位下一段。暂停、换工具或暂存后不重复使用前一段额度。 */
    Wave wave(int completed) {
        int limit = batches - completed;
        IngredientSpec[] pattern = slots.clone();
        for (int slot = 0; slot < slots.length; slot++) {
            if (slots[slot] == null || !slots[slot].hasMaterialChoice()) continue;
            int skip = completed;
            for (int key = 0; key < materials.size(); key++) {
                int quantity = assigned[slot][key];
                if (quantity > skip) {
                    pattern[slot] = IngredientSpec.consumed(materials.get(key), 1);
                    limit = Math.min(limit, quantity - skip);
                    break;
                }
                skip -= quantity;
            }
        }
        return new Wave(pattern, limit, choices);
    }
}
