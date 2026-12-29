package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.client.RtsI18n;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 仿真回填的「手选优先」检查（用户 2026-12-23 决定）。
 *
 * <p>订单已有手动树，或仿真计划覆盖到的物品上存在生效的手选配方 / pin / 收藏 / 样板时，
 * 不用仿真路线覆盖该订单的配方树，而是提示用户先清除手选再仿真。
 * 与仿真无关的 pin（例如计划树里根本没有的物品）不算冲突，避免无谓地挡住仿真。</p>
 */
public final class SimulationAdoptionPolicy {
    private SimulationAdoptionPolicy() {}

    /**
     * @param entry         要回填的订单（可空；空 = 只按 pins / plan 判断）
     * @param effectivePins 该订单生效的 pin（含收藏 / 样板，由 {@code ProductionQueue.getEffectivePinnedRecipes(entry)} 给出）
     * @param plan          仿真回放得到的计划
     * @return 给玩家看的冲突项（「手动树」或物品显示名，去重后按树中首次出现顺序）；空列表 = 可以回填
     */
    public static List<String> conflicts(ProductionQueue.QueueEntry entry, Map<String, String> effectivePins,
                                         ProductionPlan plan) {
        List<String> found = new ArrayList<>();
        if (entry != null && entry.isManualTree()) found.add(RtsI18n.zhEn("手动树", "manual tree"));
        if (effectivePins == null || effectivePins.isEmpty() || plan == null || plan.rootTree == null) {
            return found;
        }
        Set<String> seenNames = new LinkedHashSet<>();
        Set<RecipeTreeNode> seenNodes = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayList<RecipeTreeNode> stack = new ArrayList<>();
        stack.add(plan.rootTree);
        while (!stack.isEmpty()) {
            RecipeTreeNode node = stack.remove(stack.size() - 1);
            if (node == null || !seenNodes.add(node)) continue;
            if (node.item != null && ProductionQueue.lookupPinnedValue(effectivePins, node.item) != null) {
                String name = node.item.displayName;
                String label = name == null || name.trim().isEmpty() ? node.item.canonicalKey() : name.trim();
                if (seenNames.add(label)) found.add(label);
            }
            if (node.children != null) {
                for (RecipeTreeNode child : node.children) {
                    if (child != null) stack.add(child);
                }
            }
        }
        return found;
    }
}
