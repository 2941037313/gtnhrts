package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FluidContainersTest {
    @Test void separateOutputKindsRequireDistinctCarriersEvenBelowOneBucket() {
        var water = ItemKey.fluid("water");
        var oxygen = ItemKey.fluid("oxygen");
        var stage = stage(water, 500, 2, List.of(new RecipeStep.ItemAmount(oxygen, 72),
                new RecipeStep.ItemAmount(water, 5)));
        assertEquals(java.util.Map.of(water, 510, oxygen, 144), FluidContainers.drainDemand(stage, 500));
        assertEquals(java.util.Map.of(water, 10, oxygen, 144), FluidContainers.drainDemand(stage, 1000));
    }

    @Test void aLargeCarrierCanCollectEvenDuringCellBootstrap() {
        assertEquals(true, com.gtnhrts.production.scheduling.policy.CollectEligibilityPolicy
                .canVisitWithCarriers(false, 8000, 0, 1, true, false));
        assertEquals(false, com.gtnhrts.production.scheduling.policy.CollectEligibilityPolicy
                .canVisitWithCarriers(false, 8000, 0, 0, false, false));
        assertEquals(false, com.gtnhrts.production.scheduling.policy.CollectEligibilityPolicy
                .canVisitWithCarriers(false, 8000, 1, 0, true, false));
    }

    @Test void fetchEnoughEmptiesForTheWholeTankLoadLessTheCellsAlreadyInTheBag() {
        assertEquals(1, FluidContainers.carrierCount(1_152_000, 4_000_000, 64, 64));
        assertEquals(2, FluidContainers.carrierCount(4000 - 2 * 1000, 1000, 64, 64));
        assertEquals(58, FluidContainers.carrierCount(64000 - 6000, 1000, 200, 64));
        assertEquals(4, FluidContainers.carrierCount(3500, 1000, 200, 64));
        assertEquals(1, FluidContainers.carrierCount(64000, 64000, 4, 1));
        assertEquals(6, FluidContainers.carrierCount(64000, 1000, 6, 64));
    }

    private static PlannedStage stage(ItemKey output, int perBatch, int batches, List<RecipeStep.ItemAmount> extras) {
        RecipeStep recipe = new RecipeStep("test", RecipeStep.Kind.GT_MACHINE, "test:machine", 1, -1, 40,
                Collections.emptyList(), Collections.emptyList(), false, output, perBatch, extras);
        return new PlannedStage(0, recipe, null, batches, batches * perBatch,
                Collections.emptyMap(), Collections.emptyList());
    }

    @Test
    void collectionCarriesOneSpareCellAndOnlyCountsRemainingOutput() {
        PlannedStage fluid = stage(ItemKey.fluid("water"), 1500, 3, Collections.emptyList());
        assertEquals(5, FluidContainers.drainCellTarget(fluid, 0, false));
        assertEquals(6, FluidContainers.drainCellTarget(fluid, 0, true));
        assertEquals(4, FluidContainers.drainCellTarget(fluid, 1500, true));
        assertEquals(2, FluidContainers.drainCellTarget(fluid, 4500, true));
    }

    @Test
    void solidOutputCountsByproductPerRemainingBatchAndRespectsSlotLimit() {
        PlannedStage byproduct = stage(ItemKey.of("test:dust"), 2, 10,
                Collections.singletonList(new RecipeStep.ItemAmount(ItemKey.fluid("water"), 600)));
        assertEquals(6, FluidContainers.drainCellTarget(byproduct, 0, false));
        assertEquals(4, FluidContainers.drainCellTarget(byproduct, 10, true));
        PlannedStage large = stage(ItemKey.fluid("water"), 1000, 64, Collections.emptyList());
        assertEquals(32, FluidContainers.drainCellTarget(large, 0, false));
        assertEquals(32, FluidContainers.drainCellTarget(large, 0, true));
    }
}
