package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RecoveryContinuityTest {
    private static final ItemKey TARGET = ItemKey.of("test:plate");
    private static final ItemKey INPUT = ItemKey.of("test:ingot");
    private static final BlockPos3 POS = new BlockPos3(10, 64, 2);

    private static PlannedStage stage(int index, ItemKey output, int count) {
        var machine = WorldStation.gtMachine(POS, "gt.recipe.bender", "Bender", 2, 101, -1);
        var recipe = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(INPUT, 1)), List.of(), false, output, 1, List.of());
        return new PlannedStage(index, recipe, machine, count, count, Map.of(INPUT, count), List.of());
    }

    private static RecoverySnapshot order() {
        return new RecoverySnapshot(TARGET, 10, 5, true, List.of(), 10L,
                Map.of(TARGET.canonicalKey(), "press"), Map.of()).bind("A");
    }

    @Test void sameTargetDoesNotGiveAnotherEntryOwnershipOfTheSnapshot() {
        var snapshot = order();
        assertTrue(snapshot.matchesOrder("A", TARGET));
        assertFalse(snapshot.matchesOrder("B", TARGET));
        assertFalse(snapshot.matchesOrder(null, TARGET));
        assertFalse(snapshot.matchesOrder("A", INPUT));
        assertFalse(snapshot.matchesOrder("A", ItemKey.of("test:plate", ItemKey.WILDCARD_META)));
    }

    @Test void confirmedReceiptsSurviveOffloadAndRepeatedReplansWithoutDoubleCredit(@TempDir Path dir) {
        var first = stage(0, TARGET, 3);
        var second = stage(1, TARGET, 7);
        var plan = ProductionPlan.ok(TARGET, 10, List.of(first, second), Map.of(), Map.of(), null);
        var run = new ActiveMachineRun(second, 0);
        run.collectedOutput = 2;
        var snapshot = order().withProgress(plan, i -> i == 0, List.of(run), key -> 10);
        assertEquals(5, snapshot.computeRemaining(10));
        assertEquals(5, snapshot.computeRemaining(5));
        snapshot = snapshot.withProgress(plan, i -> i == 0, List.of(run), key -> 5);
        var file = dir.resolve("recovery.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, snapshot);
        var saved = JobRecoveryManager.readSnapshot(file);
        assertNotNull(saved);
        assertEquals(5, saved.computeRemaining(5));
        var remaining = stage(0, TARGET, 5);
        var resumed = ProductionPlan.ok(TARGET, 5, List.of(remaining), Map.of(), Map.of(), null);
        var nextRun = new ActiveMachineRun(remaining, 0);
        nextRun.collectedOutput = 3;
        var next = saved.withProgress(resumed, i -> false, List.of(nextRun), key -> 8);
        assertEquals(2, next.computeRemaining(8));
        assertEquals(2, next.withPreviousOutput(12).computeRemaining(20));
        assertEquals(2, next.afterHarvest(8).computeRemaining(5));
        assertEquals(1, next.receivedTarget(1).afterHarvest(9).computeRemaining(5));
    }

    @Test void intermediateOrPreloadOutputsAndFinishedRunsDoNotGetCountedTwice() {
        var intermediate = stage(0, INPUT, 8);
        var product = stage(1, TARGET, 2);
        var last = stage(2, TARGET, 8);
        var plan = ProductionPlan.ok(TARGET, 10, List.of(intermediate, product, last), Map.of(), Map.of(), null);
        var old = new ActiveMachineRun(last, 0);
        old.checkingOldOutputs = true;
        old.collectedOutput = 8;
        var done = new ActiveMachineRun(product, 0);
        done.collectedOutput = 2;
        var checked = order().withProgress(plan, i -> i < 2, List.of(old, done), item -> 5);
        assertEquals(8, checked.computeRemaining(5));
    }

    @Test void dedicatedLinePositionsAreNeverTreatedAsPublicMachines(@TempDir Path dir) {
        var stage = stage(0, TARGET, 10);
        var plan = ProductionPlan.ok(TARGET, 10, List.of(stage), Map.of(), Map.of(), null);
        var run = new ActiveMachineRun(stage, 0);
        var output = ProductionLine.PortBinding.generic(POS.offset(1, 0, 0), ProductionLine.PortRole.OUTPUT_PORT);
        run.boundLine = ProductionLine.singleMachineProxy("line", "压板线", POS, List.of(), List.of(output), null);
        assertEquals(0, JobRecoveryManager.outstandingOutput(run));
        run.remainingItemsToLoad.put(INPUT, 4);
        run.loadedOnce = true;
        run.collectedOutput = 2;
        assertEquals(4, JobRecoveryManager.outstandingOutput(run));
        var snap = order().withProgress(plan, i -> false, List.of(run), item -> 7);
        assertTrue(snap.needsHarvest());
        assertTrue(JobRecoveryManager.collectInFlightPositions(List.of(run)).isEmpty());
        var file = dir.resolve("order.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, snap);
        var saved = JobRecoveryManager.readSnapshot(file);
        assertNotNull(saved);
        assertEquals(snap.pendingDeliveries, saved.pendingDeliveries);
        assertEquals(11, saved.pendingDeliveries.get(0).requiredInBag());
        assertEquals(4, saved.afterHarvest(11).computeRemaining(5));
        assertFalse(saved.afterHarvest(11).needsHarvest());
        assertEquals(4, saved.forEntry(10, Map.of()).computeRemaining(11));
        var offloaded = order().withProgress(plan, i -> false, List.of(run), item -> 0);
        assertEquals(4, offloaded.afterHarvest(4).computeRemaining(0));
    }
}
