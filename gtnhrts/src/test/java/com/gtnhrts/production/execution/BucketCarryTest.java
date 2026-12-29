package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BucketCarryTest {
    @Test
    void keepsCurrentIngredientsAndLeavesHotbarAlone() {
        ItemKey water = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater");
        ItemKey concrete = ItemKey.of("dreamcraft:dreamcraft_Concrete_bucket");
        Map<Integer, ItemKey> slots = new LinkedHashMap<>();
        slots.put(2, water);
        slots.put(4, concrete);
        for (int i = 9; i < 22; i++) slots.put(i, water);
        for (int i = 22; i < 34; i++) slots.put(i, concrete);

        Map<Integer, ItemKey> surplus = ProductionJob.selectSurplusBuckets(
                slots, Collections.singletonMap(concrete, 4), 0, 4);
        assertFalse(surplus.containsKey(2));
        assertFalse(surplus.containsKey(4));
        assertEquals(4L, slots.values().stream().filter(concrete::equals).count()
                - surplus.values().stream().filter(concrete::equals).count());
        assertEquals(13L, surplus.values().stream().filter(water::equals).count());

        // 下一轮要新增四个桶，但快捷栏里已有两桶，仍应只回存主背包。
        surplus = ProductionJob.selectSurplusBuckets(slots, Collections.emptyMap(), 0, 0);
        assertEquals(25, surplus.size());
        assertTrue(surplus.keySet().stream().allMatch(i -> i >= 9));
    }
}
