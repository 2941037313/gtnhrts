package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PlanStockTest {
    @Test
    void unverifiedBranchStillReportsTheKnownShortageWhileAnotherLineProducesSteam() {
        ItemKey plate = ItemKey.of("test:plate");
        ItemKey steam = ItemKey.fluid("steam");
        Map<ItemKey, Integer> stock = Map.of(plate, 1, steam, 1000);
        ProductionPlan diagnostic = ProductionPlan.fail(plate, 3, stock, List.of(),
                RecipeTreeNode.unverifiedLeaf(plate, 3, 1, false), "unverified");
        PlanStock demand = new PlanStock(List.of(diagnostic), null);
        assertTrue(demand.same(stock, Map.of(plate, 1, steam, 2000)));
        assertFalse(demand.same(stock, Map.of(plate, 3, steam, 2000)));
        assertFalse(diagnostic.success);
    }

    @Test
    void earlierFullBucketIsNoLongerAvailableToSupplyTheNextMachine() {
        ItemKey bucket = ItemKey.of("minecraft:water_bucket");
        ItemKey water = ItemKey.fluid("water");
        Map<ItemKey, Integer> stock = Map.of(bucket, 1, water, 2500);
        ProductionPlan first = ProductionPlan.ok(ItemKey.of("test:bucket_product"), 1, List.of(),
                Map.of(bucket, 1), stock, null);
        ProductionPlan second = ProductionPlan.ok(ItemKey.of("test:fluid_product"), 1, List.of(),
                Map.of(water, 1000), Map.of(water, 1500), null);
        PlanStock demand = new PlanStock(List.of(first, second), null);
        assertTrue(demand.same(stock, Map.of(bucket, 1, water, 2000)));
        assertTrue(demand.crossedThreshold(stock, Map.of(bucket, 1, water, 1999)));
    }
}
