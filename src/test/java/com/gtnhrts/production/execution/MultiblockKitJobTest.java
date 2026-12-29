package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class MultiblockKitJobTest {
    final ItemKey controller = ItemKey.of("test:machine"), hatch = ItemKey.of("test:hatch"),
            steel = ItemKey.of("test:steel");
    final Map<String, String> pins;
    final ProductionPlan plan;

    MultiblockKitJobTest() {
        var row = new ProductionQueue.QueueEntry(controller, null, 1);
        var goals = new LinkedHashMap<ItemKey, Integer>();
        goals.put(controller, 1);
        goals.put(hatch, 2);
        row.setKitTargets(goals);
        pins = new ProductionQueue().getEffectivePinnedRecipes(row);
        plan = ProductionPlanner.plan(controller, 1, true, Map.of(steel, 3), List.of(),
                item -> !goals.containsKey(item) ? List.of() : List.of(new RecipeStep(item.registryId,
                        RecipeStep.Kind.CRAFTING_2X2, "", 0, -1, 1, List.of(IngredientSpec.consumed(steel, 1)),
                        List.of(), false, item, 1, List.of())), pins);
        assertTrue(plan.success, plan.summary);
    }

    private int stage(ItemKey output) {
        return plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(output)).findFirst().orElseThrow().stageIndex;
    }

    @Test void controllerAloneCannotStartFinalReturns() {
        assertEquals(2, plan.stages.size());
        var job = new ProductionJob(plan);
        assertFalse(job.allStagesFinished());
        job.markStageCompleted(stage(controller));
        job.markStageCompleted(stage(controller));
        assertFalse(job.allStagesFinished());
        assertNotEquals(ProductionJob.State.COMPLETED, job.getState());
        job.markStageCompleted(stage(hatch));
        assertTrue(job.allStagesFinished());
        assertEquals(Map.of(controller, 1, hatch, 2), RecipeTreeSummary.from(plan).products);
        assertEquals(Map.of(steel, 3), RecipeTreeSummary.from(plan).materials);
    }

    @Test void finishedHatchesAreDeliverablesNotIntermediateReturns() {
        var finished = new boolean[plan.stages.size()];
        finished[stage(hatch)] = true;
        var reservations = new JobReservations(plan, finished, Map.of());
        assertEquals(2, reservations.outstanding().get(hatch));
        assertEquals(2, reservations.protectedIngredients().get(hatch));
        assertFalse(new OrderStorageReturns().trackOutput(plan, hatch));
        assertFalse(reservations.outstanding().containsKey(controller));
    }

    @Test void depositedPartialCraftSurvivesResumeWithoutCompletingTheOtherBranch() {
        var job = new ProductionJob(plan);
        job.recordCraftReceipt(stage(hatch), 1);
        var received = OrderIntermediates.begin(controller, pins, key -> 0)
                .checkpoint(plan, job::isStageCompleted, List.of(), key -> 0,
                        job.partialCraftProduct(), job.partialCraftItems());
        assertEquals(Map.of(hatch, 1), received.available(key -> 0));
        assertFalse(job.allStagesFinished());
    }

    @Test void recoveryRestoresPhysicalReceiptsNotControllerCount() {
        var snap = new JobRecoveryManager.RecoverySnapshot(controller, 1, 0, true, List.of(), 0, pins, Map.of());
        assertEquals(1, snap.computeRemaining(1));
        var received = OrderIntermediates.begin(controller, pins, key -> 4)
                .checkpoint(plan, i -> i == stage(controller), List.of(), key -> 5);
        var saved = new Properties();
        received.write(saved);
        assertEquals(Map.of(controller, 1), OrderIntermediates.read(saved).available(key -> 5));
    }
}
