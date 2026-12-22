package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Ae2MirrorPolicyTest {
    @Test void knownGridsOverrideItemSimilarity() {
        var first = new Object();
        var stock = Map.of(ItemKey.of("test:ore"), 64);
        assertFalse(Ae2MirrorPolicy.same(first, new Object(), stock, stock, 1));
        assertTrue(Ae2MirrorPolicy.same(first, first, stock, Map.of(), 1));
    }

    @Test void toleratesSmallChangesOnlyOnRecentOtherwiseIdenticalLargeNetworks() {
        var a = new LinkedHashMap<ItemKey, Integer>();
        for (int i = 0; i < 20; i++) a.put(ItemKey.of("test:ore", i, "Ore"), i + 100);
        var b = new LinkedHashMap<>(a);
        var first = a.keySet().iterator().next();
        b.put(first, 101);
        assertTrue(Ae2MirrorPolicy.same(null, null, a, b, 800));
        assertFalse(Ae2MirrorPolicy.same(null, null, a, b, 61000));
        assertFalse(Ae2MirrorPolicy.same(null, null, Map.of(first, 1), Map.of(first, 2), 2));
        b.put(first, 80000);
        assertFalse(Ae2MirrorPolicy.same(null, null, a, b, 1000));
    }
}
