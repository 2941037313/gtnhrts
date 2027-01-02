package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.execution.ItemMovements.*;
import static org.junit.jupiter.api.Assertions.*;

class ItemMovementsTest {
    private static final ItemKey TOOL = new ItemKey("mod:hammer", 9, "Steel hammer", Set.of());
    private static final ItemKey PRODUCT = new ItemKey("mod:ingot", 0, "钛锭", Set.of());
    private final Order order = new Order("a-640", PRODUCT);

    @BeforeEach @AfterEach void reset() { clear(); }

    @Test void checkpointRetainsConfirmedPortTotalsAfterJournalRotation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var field = ProductionJob.class.getDeclaredField("movementOrder");
        field.setAccessible(true);
        var job = new ProductionJob(ProductionPlan.ok(PRODUCT, 640, List.of(), Map.of(), Map.of(), null));
        field.set(job, order);
        var pos = new BlockPos3(4, 60, 18);
        var salt = ItemKey.of("test:salt");
        enter(order);
        order.stage = 7;
        long revision = spentRevision();
        machine(Action.LOAD, salt, 61, true, pos, 3, 11);
        confirmedAt(Action.FREE_SPACE, pos.up(), PRODUCT, 64);
        for (int i = 0; i <= LIMIT; i++) record(Status.UNKNOWN, Action.LOAD, salt, 0, "", "", "pending");
        assertNull(lastConfirmed(rows(order.id, ""), salt));
        assertTrue(job.diagnosticDetail().contains("LOAD @" + pos + " test:salt@0 61件"));
        assertFalse(order.diagnostic().contains("pending"));
        assertTrue(spentSince(revision, salt));
        assertFalse(spentSince(revision, TOOL));
        var origin = new JobRecoveryManager.RecoverySnapshot(PRODUCT, 640, 0, true, List.of(), 1).bind(order.id);
        var saved = origin.checkpointJob(null, true, job);
        assertTrue(saved.transfers().same(origin.checkpointJob(null, true, job).transfers()));
        var file = dir.resolve("progress").toFile();
        JobRecoveryManager.writeSnapshot(file, saved);
        clear();
        var restored = JobRecoveryManager.readSnapshot(file);
        assertEquals(61, restored.transfers().totals.get(new OrderTransfers.Key(7, Action.LOAD, pos, salt)));
        assertEquals(64, restored.transfers().totals.get(new OrderTransfers.Key(7, Action.FREE_SPACE, pos.up(), PRODUCT)));
        assertEquals(640, restored.computeRemaining(0), "storing existing stock does not manufacture products");
        assertEquals(7, ProductionJob.offloadGoal(5, 7, false));
        assertEquals(7, ProductionJob.offloadGoal(6, 7, false));
        assertEquals(1, ProductionJob.offloadGoal(0, 4, true));
    }

    @Test void failureSummaryBelongsToTheCurrentStageAndDistinguishesManualReceipts() {
        var bus = new BlockPos3(3, 64, -17);
        enter(order);
        order.stage = 1;
        machine(Action.LOAD, TOOL, 1, true, bus, 1, 2);
        order.stage = 2;
        var oxygen = ItemKey.fluid("oxygen");
        machine(Action.LOAD, oxygen, 2000, true, bus.up(), 0, 2);
        order.playerTransfer(2, bus, PRODUCT, 2, false);
        var summary = order.diagnostic();
        assertTrue(summary.contains("LOAD @" + bus.up() + " " + oxygen.canonicalKey() + " 2000L"));
        assertTrue(summary.contains("#3 -> " + bus.up() + " #1"));
        assertTrue(summary.contains("RECEIVE " + PRODUCT.canonicalKey()));
        assertFalse(summary.contains(TOOL.canonicalKey()));
    }

    @Test void aConfirmedLoanAnnotatesOneReceiptAndKeepsPlannedAndUncertainCountsSeparate() {
        var pos = new BlockPos3(4, 60, 18);
        order.stage = 4;
        var previous = enter(order);
        record(Status.PLANNED, Action.FETCH, TOOL, 2, at(pos, -1), bag(-1), "");
        move(Action.FETCH, TOOL, 1, at(pos, 11), bag(-1));
        loan(TOOL, 1, pos, 11, 12);
        record(Status.UNKNOWN, Action.RESTORE, TOOL, 0, bag(12), at(pos, 11), "No receipt");
        order.cancel();
        enter(previous);
        move(Action.FREE_SPACE, PRODUCT, 64, bag(9), at(pos, -1));
        var scoped = rows("a-640", "HAMMER");
        assertEquals(3, scoped.size());
        assertEquals(Status.UNKNOWN, scoped.get(0).status());
        assertEquals(Action.BORROW, scoped.get(1).action());
        assertEquals(1, scoped.get(1).amount());
        assertEquals(4, scoped.get(1).stage());
        assertEquals(at(pos, 11), scoped.get(1).from());
        assertEquals(bag(12), scoped.get(1).to());
        assertSame(scoped.get(1), lastConfirmed(scoped, TOOL));
        assertNull(lastConfirmed(rows("another", ""), TOOL));
        assertEquals(1, rows("a-640", "钛锭").size(), "product lookup must not include unrelated tools");
        assertEquals(Status.PLANNED, scoped.get(2).status());
        assertEquals(4, rows(null, "A-640").size());
        assertEquals(3, rows(null, "mod:hammer").size());
        assertEquals(Status.CANCELLED, rows("a-640", "钛锭").get(0).status());
        assertEquals("", rows(null, "").get(0).order());
        assertTrue(rows("another", "").isEmpty());
    }

    @Test void onlyActualLoadsByThisOrdersConsumerCanReplaceMissingBagOutput() {
        var recipe = new RecipeStep("ingot", RecipeStep.Kind.CRAFTING_3X3, "", 0, -1, 1,
                List.of(), List.of(), false, PRODUCT, 1, List.of());
        var source = new ProductionPlan.PlannedStage(0, recipe, null, 4, 4, Map.of(), List.of());
        var consumer = new ProductionPlan.PlannedStage(1, recipe, null, 4, 4, Map.of(PRODUCT, 4), List.of(), Set.of(0));
        var independent = new ProductionPlan.PlannedStage(2, recipe, null, 4, 4, Map.of(PRODUCT, 4), List.of());
        order.stages = List.of(source, consumer, independent);
        var pos = new BlockPos3(4, 60, 18);
        var run = new ActiveMachineRun(source, 0);
        enter(order);
        order.transfers.add(1, Action.LOAD, pos, PRODUCT, 1);
        run.rememberOutputBag(0);
        run.loadedOnce = run.everSawActivity = true;
        order.transfers.add(2, Action.LOAD, pos, PRODUCT, 2);
        enter(new Order("other", PRODUCT));
        move(Action.LOAD, PRODUCT, 3, "bag", "other");
        assertEquals(0, run.unrecordedOutput(0));
        order.transfers.add(1, Action.LOAD, pos, PRODUCT, 2);
        assertEquals(2, run.unrecordedOutput(0));
        run.collectedOutput = 2;
        assertEquals(0, run.unrecordedOutput(0));
        run.observePrimary(pos, 2);
        assertTrue(run.pendingOutputHint().contains("×2"));
        run.collectedAt(pos, 1);
        assertTrue(run.pendingOutputHint().contains("×1"));
        run.collectedAt(pos, 1);
        assertEquals("", run.pendingOutputHint());
        var empty = new com.gtnhrts.world.WorkshopObservations.Contents("WAILA", 1, List.of(), true, null);
        assertTrue(run.skipEmptyOutlet(pos, empty));
        run.observePrimary(pos, 24);
        assertFalse(run.skipEmptyOutlet(pos, empty));
        assertTrue(run.pendingOutputHint().contains("×24"));
        assertTrue(run.skipEmptyOutlet(pos, new com.gtnhrts.world.WorkshopObservations.Contents(
                "MTEGUI", 2, List.of(), true, null)));
        assertFalse(run.outstandingAt(pos));
        assertEquals(2, run.collectedOutput);
    }

    @Test void replanningOrWorldInterruptionCannotBeReportedAsACancellation() throws Exception {
        var field = ProductionJob.class.getDeclaredField("movementOrder");
        field.setAccessible(true);
        var recipe = new RecipeStep("ingot", RecipeStep.Kind.CRAFTING_3X3, "", 0, -1, 1,
                List.of(), List.of(), false, PRODUCT, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, Map.of(), List.of());
        var plan = ProductionPlan.ok(PRODUCT, 1, List.of(stage), Map.of(), Map.of(), null);
        for (var outcome : List.of("REPLANNED", "INTERRUPTED", "CANCELED")) {
            var job = new ProductionJob(plan);
            assertEquals(ProductionJob.State.RUNNING, job.getState());
            field.set(job, new Order(outcome, PRODUCT));
            job.closeRecording(null, outcome);
            job.closeRecording(null, "CANCELED");
            assertEquals(outcome.equals("CANCELED") ? 1 : 0, rows(outcome, "").size());
        }
    }

    @Test void previouslyLeftMachineOutputIsShownSeparatelyFromTheCurrentOrderReceipt() {
        enter(order);
        var pos = new BlockPos3(1, 64, 2);
        machine(Action.PREVIOUS, PRODUCT, 64, false, pos, 2, -1);
        machine(Action.RECEIVE, PRODUCT, 245, false, pos, 2, -1);
        order.cancel();
        var rows = rows(order.id, "");
        assertEquals(245, rows.stream().filter(r -> r.action() == Action.RECEIVE).mapToInt(Entry::amount).sum());
        assertEquals(64, rows.stream().filter(r -> r.action() == Action.PREVIOUS).mapToInt(Entry::amount).sum());
        assertEquals(bag(-1), lastConfirmed(rows, PRODUCT).to());
        assertEquals(at(pos, 2), lastConfirmed(rows, PRODUCT).from());
    }

    @Test void historyIsBoundedAndDoesNotCrossSessions() {
        enter(order);
        for (int i = 1; i <= LIMIT + 1; i++) move(Action.RECEIVE, PRODUCT, i, "A", "B");
        var snapshot = rows(null, "");
        assertEquals(LIMIT, snapshot.size());
        assertEquals(LIMIT + 1, snapshot.get(0).amount());
        assertEquals(2, snapshot.get(LIMIT - 1).amount());
        long before = revision();
        clear();
        assertTrue(revision() > before);
        assertTrue(rows(null, "").isEmpty());
        move(Action.FETCH, TOOL, 1, "A", "B");
        assertTrue(rows("a-640", "").isEmpty());
    }
}
