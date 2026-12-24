package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.QueuePlanCache;
import com.gtnhrts.world.BlockPos3;
import java.util.LinkedHashMap;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RecipeChoiceCacheTest {
    private final BlockPos3 pos = new BlockPos3(0, 64, 0);
    private final ItemKey motor = ItemKey.of("test:motor");

    @Test void manualChoiceDependsOnRemainingToolUses() {
        var file = ItemKey.of("test:file");
        var fresh = CraftingUiApi.choiceCacheKey(1, 1, 1, pos, motor, 2, motor, 2, null,
                Map.of(file.withCraftUses(2), 1), Map.of(), List.of());
        var worn = CraftingUiApi.choiceCacheKey(1, 1, 1, pos, motor, 2, motor, 2, null,
                Map.of(file.withCraftUses(1), 1), Map.of(), List.of());
        assertNotEquals(fresh, worn);
    }

    private List<?> key(int world, int recipes, int count, int tier, int stock, String pin) {
        WorldStation machine = WorldStation.gtMachine(pos, "assembler", "Assembler", tier, 0, -1);
        return CraftingUiApi.choiceCacheKey(world, recipes, 0, pos, motor, count, motor, count, null,
                Map.of(motor, stock), Map.of(motor.canonicalKey(), pin), List.of(machine));
    }

    @Test
    void previewCanBeReusedAtStartOnlyWithTheSameRemainingStockAndPins() {
        ItemKey iron = ItemKey.of("test:iron");
        List<?> context = QueuePlanCache.context(41, 3, 0, "zh_CN", pos, null, List.of());
        Map<ItemKey, Integer> stock = new LinkedHashMap<>(Map.of(iron, 8));
        Map<String, String> pins = new LinkedHashMap<>();
        ProductionPlan plan = ProductionPlan.ok(motor, 1, List.of(), Map.of(iron, 4), stock, null);
        QueuePlanCache.remember(QueuePlanCache.orderKey(context, motor, 1, pins, stock), plan);
        stock.put(iron, 4);
        assertNull(QueuePlanCache.get(QueuePlanCache.orderKey(context, motor, 1, pins, stock)));
        stock.put(iron, 8);
        pins.put(motor.canonicalKey(), "other");
        assertNull(QueuePlanCache.get(QueuePlanCache.orderKey(context, motor, 1, pins, stock)));
        pins.clear();
        assertSame(plan, QueuePlanCache.get(QueuePlanCache.orderKey(context, motor, 1, pins, stock)));
        QueuePlanCache.clear();
        assertNull(QueuePlanCache.get(QueuePlanCache.orderKey(context, motor, 1, pins, stock)));
    }

    @Test
    void equivalentRescanHitsButChangedInputsMiss() {
        List<?> original = key(1, 1, 8, 1, 20, "A");
        Map<List<?>, String> cache = Map.of(original, "ready");
        assertEquals("ready", cache.get(key(1, 1, 8, 1, 20, "A")));
        assertFalse(cache.containsKey(key(2, 1, 8, 1, 20, "A")));
        assertFalse(cache.containsKey(key(1, 2, 8, 1, 20, "A")));
        assertFalse(cache.containsKey(key(1, 1, 1, 1, 20, "A")));
        assertFalse(cache.containsKey(key(1, 1, 8, 2, 20, "A")));
        assertFalse(cache.containsKey(key(1, 1, 8, 1, 19, "A")));
        assertFalse(cache.containsKey(key(1, 1, 8, 1, 20, "B")));
    }
}
