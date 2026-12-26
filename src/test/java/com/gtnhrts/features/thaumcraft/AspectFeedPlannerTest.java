package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AspectFeedPlannerTest {
    private static final ItemKey MIX = ItemKey.of("test:earth_and_life", 1);
    private static final ItemKey EARTH = ItemKey.of("test:earth");
    private static final ItemKey LIFE = ItemKey.of("test:life");
    private static final Map<String, Set<ItemKey>> ENABLED = Map.of(
            "terra", Set.of(EARTH, MIX), "victus", Set.of(LIFE, MIX));

    @Test
    void considersBothCombinedAndSeparateSourcesAndCountsSharedStockOnce() {
        var values = Map.of(MIX, Map.of("terra", 2, "victus", 2),
                EARTH, Map.of("terra", 6), LIFE, Map.of("victus", 6));
        var stock = Map.of(MIX, 5, EARTH, 2, LIFE, 2);
        assertEquals(List.of(MIX), AspectFeedPlanner.plan(Map.of("terra", 2, "victus", 2), stock, values, ENABLED));
        List<ItemKey> batch = AspectFeedPlanner.plan(Map.of("terra", 6, "victus", 6), stock, values, ENABLED);
        assertEquals(2, batch.size());
        assertEquals(Set.of(EARTH, LIFE), Set.copyOf(batch));
        assertEquals(List.of(), AspectFeedPlanner.plan(Map.of("terra", 4, "victus", 4),
                Map.of(MIX, 1), values, ENABLED));
        assertEquals(List.of(MIX, MIX), AspectFeedPlanner.plan(Map.of("terra", 4, "victus", 4),
                Map.of(MIX, 2), values, ENABLED));
    }

    @Test
    void consumesAllowedByproductsButNeverUsesThemAsAnExcuseToFeed() {
        var values = Map.of(MIX, Map.of("terra", 1, "victus", 2), EARTH, Map.of("terra", 3));
        var stock = Map.of(MIX, 1, EARTH, 12);
        var selected = Map.of("terra", Set.of(EARTH, MIX));
        // 单料先投会填满 terra，此后双料没有授权理由。唯一可执行的顺序是先投双料。
        assertEquals(List.of(MIX, EARTH),
                AspectFeedPlanner.plan(Map.of("terra", 3, "victus", 2), stock, values, selected));
        assertTrue(AspectFeedPlanner.plan(Map.of("victus", 2), stock, values, selected).isEmpty());
        assertFalse(AspectFeedPlanner.allows(MIX, values.get(MIX), Map.of("terra", 0, "victus", 1), selected));
        assertFalse(AspectFeedPlanner.allows(MIX, values.get(MIX), Map.of("terra", 2), Map.of()));
        assertTrue(AspectFeedPlanner.plan(Map.of("terra", 2), stock, values, Map.of()).isEmpty());
    }

    @Test
    void exactIdentityAndSafetySurviveOreEquivalenceAndWildcardSelections() {
        ItemKey meta = ItemKey.of(MIX.registryId, 2);
        ItemKey wild = ItemKey.of(MIX.registryId, ItemKey.WILDCARD_META);
        ItemKey protectedItem = ItemKey.of("minecraft:diamond");
        var yields = Map.of("terra", 2);
        for (ItemKey key : List.of(meta, wild, protectedItem, ItemKey.fluid("water"), MIX.withCraftUses(10))) {
            var selected = key.equals(meta) ? Map.of("terra", Set.of(MIX)) : Map.of("terra", Set.of(key));
            assertTrue(AspectFeedPlanner.plan(yields, Map.of(key, 20), Map.of(key, yields), selected).isEmpty());
        }
    }

    @Test
    void equalItemCountMinimizesAllWasteIncludingUnrequestedAspects() {
        var greedyTrap = Map.of(MIX, Map.of("terra", 5, "victus", 5), EARTH, Map.of("terra", 6),
                LIFE, Map.of("victus", 6));
        var target = Map.of("terra", 6, "victus", 6);
        var chosen = AspectFeedPlanner.plan(target, Map.of(MIX, 1, EARTH, 1, LIFE, 1), greedyTrap, ENABLED);
        assertEquals(2, chosen.size());
        assertEquals(Set.of(EARTH, LIFE), Set.copyOf(chosen));
        var equalGain = Map.of(MIX, Map.of("terra", 6, "victus", 3), EARTH, Map.of("terra", 7));
        assertEquals(List.of(EARTH), AspectFeedPlanner.plan(Map.of("terra", 6), Map.of(MIX, 1, EARTH, 1),
                equalGain, ENABLED));
    }

    @Test
    void largeCountsCannotOverflowOrProduceAPartialPlan() {
        var maximum = Map.of("terra", Integer.MAX_VALUE);
        assertEquals(List.of(EARTH), AspectFeedPlanner.plan(maximum,
                Map.of(EARTH, Integer.MAX_VALUE), Map.of(EARTH, maximum), ENABLED));
        var one = Map.of(EARTH, Map.of("terra", 1));
        assertTrue(AspectFeedPlanner.plan(maximum, Map.of(EARTH, Integer.MAX_VALUE), one, ENABLED).isEmpty());
        assertEquals(Collections.nCopies(128, EARTH),
                AspectFeedPlanner.plan(Map.of("terra", 128), Map.of(EARTH, 128), one, ENABLED));
    }

    @Test
    void matchesExhaustiveEnumerationOfOrderedPlansWithLimitedStockAndIndependentPermissions() {
        Random rng = new Random(3871);
        for (int run = 0; run < 300; run++) {
            var stock = new HashMap<ItemKey, Integer>();
            var values = new HashMap<ItemKey, Map<String, Integer>>();
            Map<String, Set<ItemKey>> selected = Map.of("a", new HashSet<>(), "b", new HashSet<>());
            for (int i = 0; i < 4; i++) {
                ItemKey key = ItemKey.of("sample:item", i);
                stock.put(key, rng.nextInt(3));
                values.put(key, Map.of("a", rng.nextInt(5), "b", rng.nextInt(5), "other", rng.nextInt(3)));
                if (rng.nextBoolean()) selected.get("a").add(key);
                if (rng.nextBoolean()) selected.get("b").add(key);
            }
            int a = 1 + rng.nextInt(8);
            int b = 1 + rng.nextInt(8);
            int expected = enumerate(a, b, stock, values, selected);
            var actual = AspectFeedPlanner.plan(Map.of("a", a, "b", b), stock, values, selected);
            if (expected == Integer.MAX_VALUE) {
                assertTrue(actual.isEmpty(), "trial " + run);
                continue;
            }
            int score = 0;
            for (ItemKey key : actual) {
                var yield = values.get(key);
                assertTrue(stock.merge(key, -1, Integer::sum) >= 0);
                assertTrue(a > 0 && selected.get("a").contains(key) && yield.get("a") > 0
                        || b > 0 && selected.get("b").contains(key) && yield.get("b") > 0);
                a -= yield.get("a");
                b -= yield.get("b");
                score += 1000 + yield.get("a") + yield.get("b") + yield.get("other");
            }
            assertTrue(a <= 0 && b <= 0);
            assertEquals(expected, score, "trial " + run);
        }
    }

    // 这些样例总点数小于 1000。相同需求下比较总点数与比较多余点数等价。
    private static int enumerate(int a, int b, Map<ItemKey, Integer> stock, Map<ItemKey, Map<String, Integer>> values,
                                 Map<String, Set<ItemKey>> selected) {
        if (a <= 0 && b <= 0) return 0;
        int best = Integer.MAX_VALUE;
        for (ItemKey key : stock.keySet()) {
            if (stock.get(key) == 0) continue;
            var v = values.get(key);
            if (!(a > 0 && selected.get("a").contains(key) && v.get("a") > 0)
                    && !(b > 0 && selected.get("b").contains(key) && v.get("b") > 0)) continue;
            stock.merge(key, -1, Integer::sum);
            int rest = enumerate(a - v.get("a"), b - v.get("b"), stock, values, selected);
            stock.merge(key, 1, Integer::sum);
            if (rest < Integer.MAX_VALUE) best = Math.min(best, 1000 + rest + v.get("a") + v.get("b") + v.get("other"));
        }
        return best;
    }
}
