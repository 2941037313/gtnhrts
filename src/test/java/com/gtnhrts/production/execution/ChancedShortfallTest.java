package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.*;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class ChancedShortfallTest {
    private final ItemKey vanadium = ItemKey.of("test:vanadium");
    private final ItemKey first = ItemKey.of("test:almandine");
    private final ItemKey second = ItemKey.of("test:grossular");
    private final ItemKey ore = ItemKey.of("test:ore");
    private final String id = "gt.recipe.centrifuge";
    private final BlockPos3 pos = new BlockPos3(1, 64, 1);
    private final WorldStation machine = WorldStation.gtMachine(pos, id, "Centrifuge", 2, 361, -1);

    private RecipeStep spin(ItemKey powder) {
        return new RecipeStep(powder.registryId, RecipeStep.Kind.GT_MACHINE, id, 1, -1, 0, false, false,
                200, 20, List.of(consumed(powder, 1)), List.of(), false, vanadium, 1, List.of());
    }

    private final IRecipeSource source = key -> key.equals(vanadium) ? List.of(spin(first), spin(second)) : List.of();

    @Test void stockCoverageWinsEvenWhenBothPilesFallShortOfSeventyNine() {
        for (int available : List.of(200, 10)) {
            var stock = Map.of(first, 6, second, available);
            var plan = ProductionPlanner.plan(vanadium, 1, true, stock, List.of(machine), source);
            assertTrue(plan.success, plan::availabilitySummary);
            int batches = Math.min(79, available);
            assertEquals(Map.of(second, batches), plan.stages.get(0).consumedInputs);
            var choices = ProductionPlanner.recipeChoiceCandidates(vanadium, 1, stock, List.of(machine), source, pos);
            assertEquals(second.registryId, choices.get(0).recipeId);
        }
    }

    @Test void supplementFromReachableUpstreamOnly() {
        var grind = new RecipeStep("grind", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 20, List.of(consumed(ore, 1)), null, false, first, 1, List.of());
        IRecipeSource chain = key -> key.equals(first) ? List.of(grind) : source.findRecipesProducing(key);
        for (int available : List.of(0, 73)) {
            var plan = ProductionPlanner.plan(vanadium, 1, true, Map.of(first, 6, ore, available), List.of(machine), chain);
            assertTrue(plan.success, plan::availabilitySummary);
            assertEquals(6 + available, plan.stages.get(plan.stages.size() - 1).batches);
            assertEquals(available, plan.stages.stream().mapToInt(s -> s.consumedInputs.getOrDefault(ore, 0)).sum());
        }
    }

    @Test void localRetryUsesLargestAffordableWholeBatchAndUpdatesTheRun() {
        var water = ItemKey.fluid("water");
        var stage = new ProductionPlan.PlannedStage(0, spin(first), machine, 79, 1,
                Map.of(first, 79, water, 7900), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.clear();
        run.remainingFluidsToLoad.clear();
        run.chancedShortfall = true;
        assertEquals(3, ProductionJob.queueChancedRetry(run, 32, Map.of(first, 6, water, 350)));
        assertEquals(Map.of(first, 3), run.remainingItemsToLoad);
        assertEquals(Map.of(water, 300), run.remainingFluidsToLoad);
        assertEquals(82, run.maximumOutput(1));
        assertFalse(run.chancedShortfall);
        assertEquals(0, ProductionJob.queueChancedRetry(run, 32, Map.of(first, 6, water, 99)));
        assertEquals(1, run.chancedLocalRetries);
    }

    @Test void rawShortfallReasonSurvivesLocalizedStatusText() {
        String reason = "CHANCED_SHORTFALL[钒粉 0/1]";
        assertTrue(TaskManager.StopAndRecoveryPolicy.isChancedShortfall("执行失败", reason));
        assertTrue(TaskManager.StopAndRecoveryPolicy.isChancedShortfall(reason, null));
        assertFalse(TaskManager.StopAndRecoveryPolicy.isChancedShortfall(null, "MISS[钒粉]"));
    }

    @Test void deficitReplanSwitchesOnlyTheExhaustedAutomaticBranch() {
        String pin = PinnedRecipeSpec.encodeIndexedChoice(spin(first));
        var locked = Map.of(vanadium.canonicalKey(), pin, ore.canonicalKey(), "other");
        for (boolean manual : List.of(false, true)) {
            var saved = new JobRecoveryManager.RecoverySnapshot(vanadium, 1, 0, true, List.of(), 1,
                    manual ? Map.of(vanadium.canonicalKey(), pin) : Map.of(), locked, locked);
            var retry = saved.retryChancedOutput(vanadium);
            assertEquals(locked, saved.committedRecipes);
            assertEquals(manual ? locked : Map.of(ore.canonicalKey(), "other"), retry.committedRecipes);
            assertEquals(retry.committedRecipes, retry.confirmedRecipes);
            var pins = new ProductionQueue().resolveRecoveryPins(null, retry.recipePins,
                    retry.confirmedRecipes, retry.committedRecipes);
            var plan = ProductionPlanner.plan(vanadium, 1, true, Map.of(second, 200), List.of(machine), source, pins);
            assertEquals(!manual, plan.success);
            if (!manual) assertEquals(Map.of(second, 79), plan.stages.get(0).consumedInputs);
        }
    }
}
