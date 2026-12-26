package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleSnapshot;

import java.util.LinkedHashMap;
import java.util.Map;

/** 一次只扔一件，选料时合并考虑同一锅中尚需完成的配方，避免每次都按一份向上取整。 */
final class CrucibleBatch {
    private CrucibleBatch() {}

    static int plannedCrafts(int units, int gain, int water, int batchLimit) {
        if (units <= 0 || gain <= 0) return 0;
        int byWater = Math.max(1, water / ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB);
        return Math.min(1 + (units - 1) / gain, Math.min(byWater, Math.max(1, batchLimit)));
    }

    /** 汇总库存包含背包，已在包内又不能用的物品（例如改名催化剂）不可当作仓库现货。 */
    static int catalystsToFetch(int extraCrafts, int available, int carried) {
        if (extraCrafts <= 0 || available <= 0) return 0;
        return Math.min(extraCrafts, Math.max(0, available - Math.max(0, carried)));
    }

    static Map<String, Integer> missing(Map<String, Integer> recipe, Map<String, Integer> inPot, int crafts) {
        Map<String, Integer> result = new LinkedHashMap<>();
        if (recipe == null || crafts <= 0) return result;
        recipe.forEach((tag, cost) -> {
            if (cost == null || cost <= 0) return;
            int have = inPot == null ? 0 : Math.max(0, inPot.getOrDefault(tag, 0));
            long need = (long) cost * crafts - have;
            if (need > 0) result.put(tag, (int) Math.min(Integer.MAX_VALUE, need));
        });
        return result;
    }

    /** 达标后冻结一次可追加的份数。缺任一要素、水或热量就不再投料，也不为多做等待补给。 */
    static int extraCrafts(Map<String, Integer> recipe, CrucibleSnapshot pot) {
        if (recipe == null || recipe.isEmpty() || pot == null || !pot.isBoiling()) return 0;
        int crafts = pot.waterMb / ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB;
        boolean usesAspects = false;
        for (Map.Entry<String, Integer> entry : recipe.entrySet()) {
            Integer cost = entry.getValue();
            if (cost == null || cost <= 0) continue;
            usesAspects = true;
            int have = Math.max(0, pot.aspects.getOrDefault(entry.getKey(), 0));
            crafts = Math.min(crafts, have / cost);
        }
        return usesAspects ? crafts : 0;
    }
}
