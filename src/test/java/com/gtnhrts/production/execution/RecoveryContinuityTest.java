package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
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

    @Test void loweringThenRaisingATotalKeepsTheEntireFedBatchEvenAfterOffload(@TempDir Path dir) {
        var order = order().forEntry(100, Map.of()).receivedTarget(12);
        var reduced = order.forEntry(20, Map.of()).receivedTarget(18).afterHarvest(5);
        assertEquals(0, reduced.computeRemaining(5));
        var file = dir.resolve("recovery.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, reduced);
        var restored = JobRecoveryManager.readSnapshot(file);
        assertNotNull(restored);
        assertEquals(30, restored.confirmedOutput);
        assertEquals(20, restored.forEntry(50, Map.of()).computeRemaining(5));
        assertEquals(20, restored.forEntry(50, Map.of()).computeRemaining(35));
    }

    @Test void sameTargetDoesNotGiveAnotherEntryOwnershipOfTheSnapshot() {
        var snapshot = order();
        assertTrue(snapshot.matchesOrder("A", TARGET));
        assertFalse(snapshot.matchesOrder("B", TARGET));
        assertFalse(snapshot.matchesOrder(null, TARGET));
        assertFalse(snapshot.matchesOrder("A", INPUT));
        assertFalse(snapshot.matchesOrder("A", ItemKey.of("test:plate", ItemKey.WILDCARD_META)));
    }

    @Test void sixReceivedIntermediatesSurviveUnloadAndOnlyTwentySixAreStillDue(@TempDir Path dir) {
        var bucket = ItemKey.of("test:bucket");
        var press = new RecipeStep("press", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(INPUT, 2)), List.of(), false, TARGET, 1, List.of());
        var assemble = new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(TARGET, 4)), List.of(), false, bucket, 1, List.of());
        IRecipeSource recipes = key -> key.equals(bucket) ? List.of(assemble) : key.equals(TARGET) ? List.of(press) : List.of();
        var queue = new ProductionQueue();
        var row = new ProductionQueue.QueueEntry(bucket, null, 8);
        row.selectRecipe(TARGET, PinnedRecipeSpec.encodeIndexedChoice(press));
        row.setUseStock(TARGET, false);
        var pins = queue.getEffectivePinnedRecipes(row);
        var order = new RecoverySnapshot(bucket, 8, 0, true, List.of(), 1L, pins, Map.of())
                .withIntermediates(OrderIntermediates.begin(bucket, pins, item -> 3)).bind("buckets");
        var plan = ProductionPlanner.plan(bucket, 8, true, Map.of(INPUT, 64, TARGET, 3), List.of(), recipes, pins);
        assertTrue(plan.success, plan.summary);
        var job = new ProductionJob(plan);
        job.recordCraftReceipt(0, 6);
        job.recordCraftReceipt(0, 6);
        var paused = order.checkpointJob(null, true, job);
        assertEquals(0, paused.confirmedOutput);
        assertEquals(8, paused.computeRemaining(0));
        assertEquals(Map.of(TARGET, 6), paused.intermediates.available(item -> 19));
        var verified = order.intermediates.checkpoint(plan, job::isStageCompleted, List.of(), item -> 9,
                job.partialCraftProduct(), job.partialCraftItems());
        assertEquals(verified, paused.intermediates.preserveCollected(verified));
        assertEquals(verified, order.intermediates.preserveCollected(verified));
        var file = dir.resolve("buckets.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, paused);
        var saved = JobRecoveryManager.readSnapshot(file).forEntry(8, pins);
        var recovered = saved.intermediates.available(item -> 9);
        assertTrue(saved.intermediates.available(item -> 3).isEmpty());
        var stock = Map.of(TARGET, 9, INPUT, 52);
        var resume = ProductionPlanner.planWithPreview(bucket, 8, true, stock, List.of(), recipes,
                queue.resolveRecoveryPins(row, saved.recipePins, saved.confirmedRecipes, saved.committedRecipes),
                null, null, null, () -> false, recovered);
        assertTrue(resume.success, resume.summary);
        assertEquals(26, resume.stages.get(0).batches);
        assertEquals(Map.of(TARGET, 6, INPUT, 52), resume.baseResourcesUsed);
        row.setUseStock(TARGET, true);
        var useStock = queue.resolveRecoveryPins(row, saved.recipePins, saved.confirmedRecipes, saved.committedRecipes);
        assertEquals(23, ProductionPlanner.plan(bucket, 8, true, stock, List.of(), recipes, useStock).stages.get(0).batches);
    }

    @Test void firstCompletedWaterSourceDoesNotPinTheOtherNinetyNineCells(@TempDir Path dir) {
        var water = ItemKey.of("test:water_cell");
        var stages = new java.util.ArrayList<PlannedStage>();
        for (int count : new int[] { 10, 36, 63 }) {
            var input = ItemKey.of("test:feed_" + count);
            var recipe = new RecipeStep("water" + count, RecipeStep.Kind.GT_MACHINE, "mixer", 1, -1, 20,
                    List.of(IngredientSpec.consumed(input, 1)), List.of(), false, water, 1, List.of());
            stages.add(new PlannedStage(stages.size(), recipe, null, count, count, Map.of(input, count), List.of()));
        }
        stages.add(stage(3, TARGET, 1));
        var plan = ProductionPlan.ok(TARGET, 1, stages, Map.of(), Map.of(), null);
        var committed = JobRecoveryManager.collectPlanBranchPins(plan, Map.of());
        assertFalse(committed.containsKey(water.canonicalKey()));
        var job = new ProductionJob(plan);
        job.markStageCompleted(0);
        var saved = new RecoverySnapshot(TARGET, 1, 0, true, List.of(), 1L, Map.of(), Map.of(), committed)
                .checkpointJob(null, true, job);
        var file = dir.resolve("water.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, saved);
        var read = JobRecoveryManager.readSnapshot(file);
        var queue = new ProductionQueue();
        var row = new ProductionQueue.QueueEntry(TARGET, null, 1);
        var pins = queue.resolveRecoveryPins(row, read.recipePins, read.confirmedRecipes, read.committedRecipes);
        assertNull(ProductionQueue.lookupPinnedValue(pins, water));
        assertEquals(committed.get(TARGET.canonicalKey()), ProductionQueue.lookupPinnedValue(pins, TARGET));
        var manual = PinnedRecipeSpec.encodeIndexedChoice(stages.get(2).recipe);
        row.selectRecipe(water, manual);
        assertEquals(manual, ProductionQueue.lookupPinnedValue(queue.resolveRecoveryPins(row,
                read.recipePins, read.confirmedRecipes, read.committedRecipes), water));
    }

    @Test void resumeCountsOnlyTheBrassAndSteelMadeForThisTube(@TempDir Path dir) {
        var brass = ItemKey.fluid("molten.brass");
        var steel = ItemKey.fluid("molten.steel");
        var pins = Map.of("gtnhrts.stock-only/" + brass.canonicalKey(), "make-new",
                "gtnhrts.stock-only/" + steel.canonicalKey(), "make-new");
        var opening = OrderIntermediates.begin(TARGET, pins, item -> item.equals(brass) ? 288 : 0);
        var first = stage(0, brass, 144);
        var second = stage(1, steel, 576);
        var plan = ProductionPlan.ok(TARGET, 1, List.of(first, second), Map.of(), Map.of(), null);
        var run = new ActiveMachineRun(second, 0);
        var order = order().withIntermediates(opening).sharingInventory();
        var saved = order.withProgress(plan, i -> i == 0, List.of(run), item -> item.equals(brass) ? 432 : 0);
        var file = dir.resolve("tube.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, saved);
        var resumed = JobRecoveryManager.readSnapshot(file).bind("A").forEntry(1, pins);
        assertEquals(Map.of(brass, 144), resumed.intermediates.available(item -> 10000));
        var fetched = resumed.intermediates.received(Map.of(steel, 576, INPUT, 99),
                item -> item.equals(brass) ? 432 : 576);
        var replanned = resumed.withIntermediates(fetched).afterHarvest(0).checkpoint(true, List.of(), 42);
        assertEquals(Map.of(brass, 144, steel, 576), replanned.intermediates.available(item -> 10000));
        assertEquals(Map.of(steel, 100), replanned.intermediates.available(item -> 100));
        assertTrue(replanned.intermediates.available(item -> 0).isEmpty());
        assertTrue(order.intermediates.available(item -> 10000).isEmpty());
    }

    @Test void confirmedLineIntermediatesCanBeReusedOnceWithoutCreditingTheFinalProduct(@TempDir Path dir) {
        var pins = Map.of("gtnhrts.stock-only/" + INPUT.canonicalKey(), "make-new");
        var pending = order().withIntermediates(OrderIntermediates.begin(TARGET, pins, item -> 15))
                .withDeliveries(List.of(new JobRecoveryManager.Delivery(INPUT, 23, 8, "line")));
        var received = pending.deliveriesReceived().deliveriesReceived();
        assertEquals(10, received.computeRemaining(5));
        assertFalse(received.awaitsDelivery());
        var file = dir.resolve("received.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, received);
        var items = JobRecoveryManager.readSnapshot(file).intermediates;
        assertEquals(Map.of(INPUT, 8), items.available(item -> 15));
        assertEquals(Map.of(INPUT, 8), items.available(item -> 23));
        assertTrue(items.received(Map.of(), item -> 15).available(item -> 23).isEmpty());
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

    @Test void liveCollectionRequiresTheOriginalOutputBaselineAndOnlyFullyFedBatches() {
        var run = new ActiveMachineRun(stage(0, TARGET, 10), 0);
        var port = ProductionLine.PortBinding.generic(POS.offset(1, 0, 0), ProductionLine.PortRole.OUTPUT_PORT);
        run.boundLine = ProductionLine.singleMachineProxy("line", "press", POS, List.of(), List.of(port), null);
        run.loadedOnce = true;
        run.remainingItemsToLoad.put(INPUT, 2);
        var delivery = new JobRecoveryManager.Delivery(TARGET, 15, 8, "press");
        assertFalse(RecoverySnapshot.canCollect(run, delivery));
        run.baselineOutputSnapshot.put(port.pos, 12);
        assertTrue(RecoverySnapshot.canCollect(run, delivery));
        run.collectedOutput++;
        assertFalse(RecoverySnapshot.canCollect(run, delivery));
    }

    @Test void confirmedLineDeliveryIgnoresObsoleteBagBaselineButNeverRepeatsACompletedBatch() {
        var delivery = new JobRecoveryManager.Delivery(TARGET, 15, 8, "press");
        var interrupted = order().withDeliveries(List.of(delivery));
        assertEquals(0, delivery.missing(15, pos -> false));
        assertEquals(15, delivery.missing(0, pos -> false));
        var done = interrupted.deliveriesReceived();
        assertFalse(done.awaitsDelivery());
        assertEquals(2, done.computeRemaining(0));
        assertEquals(2, done.computeRemaining(13));
        assertEquals(0, done.afterHarvest(15).computeRemaining(0));
        assertSame(done, done.deliveriesReceived());
    }

    @Test void largeLineOrdersCanBeDeliveredAcrossChestsAndRestartsWithoutCountingOldStock(@TempDir Path dir) {
        var one = POS.offset(1, 0, 0);
        var two = POS.offset(2, 0, 0);
        var delivery = new JobRecoveryManager.Delivery(TARGET, 3007, 3000, "press");
        var start = new RecoverySnapshot(TARGET, 3000, 7, true, List.of(POS), 99L,
                Map.of(), Map.of()).bind("A").withDeliveries(List.of(delivery));
        assertSame(delivery, delivery.transferred(one, 7, 7, 64, 1364));
        assertSame(delivery, delivery.transferred(one, 1007, 7, 64, 64));
        var first = delivery.transferred(one, 1507, 7, 64, 1564);
        assertEquals(1500, first.missing(7, pos -> true));
        assertEquals(3000, first.missing(7, pos -> false));
        var partial = start.withDeliveries(List.of(first));
        var file = dir.resolve("partial.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, partial);
        var loaded = JobRecoveryManager.readSnapshot(file);
        assertNotNull(loaded);
        assertEquals(first, loaded.pendingDeliveries.get(0));
        assertEquals(first, start.preserveDeliveries(loaded).pendingDeliveries.get(0));
        assertEquals(delivery, start.bind("B").preserveDeliveries(loaded).pendingDeliveries.get(0));

        var next = first.transferred(two, 1507, 7, 39, 1539);
        assertEquals(0, next.missing(7, pos -> true));
        assertEquals(1500, next.missing(7, one::equals));
        var taken = next.transferred(one, 7, 507, 1564, 1064);
        assertEquals(0, taken.missing(507, pos -> true));
        assertEquals(500, taken.missing(7, pos -> true));
        var done = loaded.withDeliveries(List.of(taken)).deliveriesReceived();
        assertEquals(0, done.computeRemaining(7));
        assertTrue(done.pendingDeliveries.isEmpty());
        assertEquals(List.of(POS), done.inFlightMachines);
        assertSame(done, done.deliveriesReceived());
    }

    @Test void offloadedIntermediateProductsNeverAdvanceTheFinalTarget() {
        var extra = new JobRecoveryManager.Delivery(INPUT, 4, 4, "secondary").transferred(POS, 4, 0, 12, 16);
        assertEquals(0, extra.missing(0, pos -> true));
        var result = order().receivedTarget(3).withDeliveries(List.of(extra)).deliveriesReceived();
        assertEquals(7, result.computeRemaining(0));
    }
}
