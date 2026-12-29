package com.rtsforeman.legacy.production.recipe;

import java.util.*;

/** 任务书的可选材料只用于比较已有配方。一次规划始终读取同一份快照。 */
public final class QuestRecipeHints {
    private static volatile QuestRecipeHints current = new QuestRecipeHints(Collections.emptyMap());
    private final Map<ItemKey, List<Set<ItemKey>>> byOutput;

    private QuestRecipeHints(Map<ItemKey, List<Set<ItemKey>>> byOutput) {
        this.byOutput = byOutput;
    }

    public static QuestRecipeHints current() { return current; }

    public static void reset() {
        if (!current.byOutput.isEmpty()) current = new QuestRecipeHints(Collections.emptyMap());
    }

    public static final class Builder {
        private final Map<ItemKey, List<Set<ItemKey>>> rows = new HashMap<>();

        public void add(ItemKey output, Collection<ItemKey> materials) {
            if (output == null || output.meta == ItemKey.WILDCARD_META) return;
            Set<ItemKey> distinct = new HashSet<>(materials);
            distinct.removeIf(k -> k == null || k.meta == ItemKey.WILDCARD_META || output.equals(k));
            if (!distinct.isEmpty()) rows.computeIfAbsent(output, k -> new ArrayList<>()).add(distinct);
        }

        public void publish() {
            if (current.byOutput.equals(rows)) return;
            Map<ItemKey, List<Set<ItemKey>>> copy = new HashMap<>();
            rows.forEach((item, groups) -> copy.put(item, new ArrayList<>(groups)));
            current = new QuestRecipeHints(copy);
        }
    }

    /** 同一任务至少匹配两种耗材，若任务只列了一种则要求命中该种。不同任务不能拼成一条。 */
    public int score(RecipeStep recipe) {
        if (recipe == null || recipe.isRecycle || recipe.outputChance < 10000) return 0;
        List<Set<ItemKey>> groups = byOutput.get(recipe.primaryOutput);
        if (groups == null) return 0;
        int best = 0;
        for (Set<ItemKey> group : groups) {
            Set<ItemKey> matched = new HashSet<>();
            for (IngredientSpec input : recipe.inputs) {
                if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
                // 一个矿辞槽有多种可选物品，也只能为本次匹配贡献一种材料。
                for (ItemKey key : input.alternatives) {
                    if (group.contains(key) && matched.add(key)) break;
                }
            }
            if (matched.size() >= Math.min(2, group.size())) best = Math.max(best, matched.size());
        }
        return best;
    }
}
