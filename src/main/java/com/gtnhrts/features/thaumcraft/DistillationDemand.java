package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 缺罐量用于判断何时收取，缺料量用于决定是否还须投料。两者相差蒸馏器内的实际存量。 */
record DistillationDemand(Map<String, Integer> toBottle, Map<String, Integer> toDistill) {
    static DistillationDemand from(Map<String, Integer> altarDeficit, Map<ItemKey, Integer> stock,
                                   Set<ItemKey> excluded, List<AlembicSnapshot> alembics) {
        var jars = new LinkedHashMap<>(altarDeficit);
        for (var entry : stock.entrySet()) {
            if (jars.isEmpty()) break;
            ItemKey key = entry.getKey();
            if (key == null || entry.getValue() == null || entry.getValue() <= 0 || excluded.contains(key)
                    || !ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry(
                            ThaumcraftMagicBridge.FILLED_JAR_ID, key.registryId)) continue;
            var contents = ThaumcraftMagicBridge.parseFilledJarKeySuffix(key.registryId);
            contents.forEach((aspect, amount) -> subtract(jars, aspect, (long) amount * entry.getValue()));
        }
        var feed = new LinkedHashMap<>(jars);
        for (AlembicSnapshot a : alembics) {
            if (a != null) subtract(feed, a.aspectTag, a.amount);
        }
        return new DistillationDemand(jars, feed);
    }

    private static void subtract(Map<String, Integer> amounts, String tag, long count) {
        if (count > 0) amounts.computeIfPresent(tag, (key, have) -> count >= have ? null : have - (int) count);
    }
}
