package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class QueueWorkPlanTest {
    private static final String BLAST = "gt.recipe.blastfurnace";
    private static final String COOL = "gt.recipe.vacuumfreezer";
    private static final ItemKey POWDER = ItemKey.of("test:dust");
    private static final ItemKey HOT = ItemKey.of("test:hot");
    private static final ItemKey COLD = ItemKey.of("test:cold");
    private static final BlockPos3 FEED = new BlockPos3(14, 68, 73);
    private static final BlockPos3 OUTPUT = new BlockPos3(16, 68, 73);
    private static final WorldStation EBF = WorldStation.gtMultiblock(new BlockPos3(15, 68, 71), BLAST,
            "EBF", 3, 1000, 2801, false, List.of(), List.of(FEED), List.of(OUTPUT), List.of(), List.of());

    private static PlannedStage step(int index, String machine, String recipe, ItemKey input, ItemKey out, int amount) {
        var method = new RecipeStep(recipe, RecipeStep.Kind.GT_MACHINE, machine, 1, -1, 160,
                List.of(IngredientSpec.consumed(input, 1)), null, false, out, 1, List.of());
        return new PlannedStage(index, method, machine.equals(BLAST) ? EBF : null, amount, amount,
                Map.of(input, amount), List.of(), index == 0 ? Set.of() : Set.of(index - 1));
    }

    private static QueueWorkPlan.Work order(String id, int count, String smelting) {
        var item = ItemKey.of("test:" + id);
        var stages = List.of(step(0, BLAST, smelting, POWDER, HOT, count),
                step(1, COOL, "cool", HOT, COLD, count), step(2, "press", id, COLD, item, count));
        var plan = ProductionPlan.ok(item, count, stages, Map.of(POWDER, count), Map.of(POWDER, 50), null);
        return new QueueWorkPlan.Work(new QueueWorkPlan.Order(id, item, count, Map.of("hot", smelting)), plan, plan);
    }

    @Test void threeOrdersLoadOnceThenChillOnceWithoutChangingTheirMethodsOrTotals() {
        var jobs = QueueWorkPlan.combine(List.of(order("press", 4, "kanthal"), order("wire", 6, "kanthal"),
                order("reactor", 3, "kanthal"), order("other", 2, "different circuit")));
        var lead = jobs.get(0).execution();
        assertEquals(13, lead.stages.get(0).batches);
        assertEquals(Map.of(POWDER, 13), lead.stages.get(0).consumedInputs);
        assertEquals(Map.of(HOT, 13), lead.stages.get(1).consumedInputs);
        assertEquals(Map.of(COLD, 4), lead.stages.get(2).consumedInputs);
        assertEquals(4, lead.targetCount);
        assertEquals(4, jobs.get(0).original().stages.get(0).batches);
        assertEquals(3, jobs.get(3).execution().stages.size());
        for (int i : List.of(1, 2)) {
            var tail = jobs.get(i).execution();
            assertEquals(1, tail.stages.size());
            assertEquals(0, tail.stages.get(0).stageIndex);
            assertTrue(tail.stages.get(0).dependsOn.isEmpty());
            assertEquals(Map.of(COLD, tail.targetCount), tail.stages.get(0).consumedInputs);
            assertEquals(3, jobs.get(i).original().stages.size());
        }
        var done = new boolean[3];
        var reservations = new JobReservations(lead, done, Map.of());
        assertEquals(Map.of(POWDER, 13), reservations.outstanding());
        done[0] = true;
        assertEquals(Map.of(HOT, 13), reservations.outstanding());
        done[1] = true;
        assertEquals(Map.of(COLD, 4), reservations.outstanding());
    }

    @Test void movingARequiredMixerStageReindexesBothDependencyChains() {
        var tail = order("wire", 6, "kanthal");
        var dry = ItemKey.of("test:dry");
        tail = tail.withStages(List.of(step(0, "mixer", "mix", dry, POWDER, 6),
                step(1, BLAST, "kanthal", POWDER, HOT, 6), step(2, COOL, "cool", HOT, COLD, 6),
                step(3, "press", "wire", COLD, tail.order().target(), 6)));
        var jobs = QueueWorkPlan.combine(List.of(order("press", 4, "kanthal"), tail));
        var stages = jobs.get(0).execution().stages;
        assertEquals(4, stages.size());
        assertEquals(10, stages.get(1).batches);
        assertEquals(Set.of(0), stages.get(1).dependsOn);
        assertEquals(Set.of(1), stages.get(2).dependsOn);
        assertEquals(Set.of(2), stages.get(3).dependsOn);
        assertEquals(Map.of(POWDER, 4, dry, 6), new JobReservations(jobs.get(0).execution(),
                new boolean[4], Map.of()).outstanding());
    }

    @Test void missingBranchStillReservesWhatIsOnHandAndDoesNotStopLaterOrders() {
        var first = order("press", 4, "kanthal");
        var wire = order("wire", 6, "kanthal");
        var reactor = order("reactor", 3, "kanthal");
        var stock = new LinkedHashMap<>(Map.of(POWDER, 13));
        var seen = new ArrayList<Integer>();
        var plans = QueueWorkPlan.plan(List.of(first.order(), wire.order(), reactor.order()), stock, (requested, left) -> {
            seen.add(left.getOrDefault(POWDER, 0));
            if (requested == first.order()) {
                var tree = new RecipeTreeNode(requested.target(), 4, 0, 0, null, null, 0, false, true, "",
                        List.of(RecipeTreeNode.fromStock(POWDER, 4, false), RecipeTreeNode.missingLeaf(COLD, 1, 0, false, "")));
                return ProductionPlan.fail(requested.target(), 4, left, List.of(), tree, "missing");
            }
            return requested == wire.order() ? wire.original() : reactor.original();
        });
        assertEquals(List.of(13, 9, 3), seen);
        assertEquals(13, stock.get(POWDER));
        assertEquals(9, QueueWorkPlan.combine(plans).get(1).execution().stages.get(0).batches);
    }

    @Test void oneInvalidRecipeDoesNotDiscardOtherOrdersOrSwallowCancellation() {
        var first = order("press", 4, "kanthal");
        var broken = order("wire", 6, "kanthal");
        var last = order("reactor", 3, "kanthal");
        var orders = List.of(first.order(), broken.order(), last.order());
        var plans = QueueWorkPlan.plan(orders, Map.of(POWDER, 7), (item, left) -> {
            if (item == broken.order()) throw new IllegalArgumentException("broken test recipe");
            if (item == first.order()) return first.original();
            assertEquals(3, left.get(POWDER));
            return last.original();
        });
        assertSame(first.original(), plans.get(0).original());
        assertFalse(plans.get(1).original().success);
        assertSame(last.original(), plans.get(2).original());
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> QueueWorkPlan.plan(orders, Map.of(), (item, left) -> {
                    throw new java.util.concurrent.CancellationException();
                }));
    }

    private static QueueSchedule.Worker worker(QueueWorkPlan.Work work) {
        var snap = new JobRecoveryManager.RecoverySnapshot(work.order().target(), work.order().count(),
                0, true, List.of(), 1).bind(work.order().id());
        return new QueueSchedule.Worker(new ProductionJob(work.execution()), snap);
    }

    @Test void pausedOrderKeepsItsMachineButCannotRunUntilExplicitlyResumed() {
        var schedule = new QueueSchedule();
        var first = worker(order("press", 4, "kanthal"));
        var second = worker(order("wire", 6, "kanthal"));
        var ids = List.of("press", "wire");
        var run = new ActiveMachineRun(first.job().getPlan().stages.get(0), 0);
        schedule.pause("press", List.of(run));
        schedule.resetWorkers();
        assertTrue(schedule.scheduled("press"));
        assertNull(schedule.next(ids, "press"));
        var dispatch = new MachineDispatch(second.job().getPlan(), new boolean[3], Map.of());
        dispatch.queueMachines(schedule.context(ids, "wire").machines());
        assertTrue(dispatch.isOccupied(EBF.pos));
        for (int tick = 0; tick < 40; tick++) {
            schedule.advance(null);
            schedule.observed("wire", true, false);
            assertEquals("wire", schedule.next(ids, "wire"));
        }
        schedule.remove("wire");
        assertNull(schedule.next(List.of("press"), null));
        assertTrue(schedule.paused("press"));
        assertEquals(List.of(run), schedule.singleOrder().machines());
        assertTrue(schedule.singleOrder().held().contains(run));
        schedule.requestResume("press");
        assertFalse(schedule.scheduled("press"));
        assertFalse(schedule.singleOrder().held().contains(run));
        assertEquals(List.of(run), schedule.context(ids, "wire").machines());
        schedule.resume("press");
        assertTrue(schedule.singleOrder().machines().isEmpty());
        assertEquals("press", schedule.next(List.of("press"), "press"));
        schedule.pause("press", List.of(run));
        schedule.remove("press");
        assertFalse(schedule.paused("press"));
        schedule.pause("press", List.of(run));
        schedule.reset();
        assertFalse(schedule.paused("press"));
    }

    @Test void checkCurrentTreeFirstThenUseAnotherMachineAndReturnToEarlierWorkAfterProgress() {
        var schedule = new QueueSchedule();
        var ids = List.of("press", "wire", "reactor");
        schedule.park(worker(order("wire", 6, "kanthal")));
        schedule.park(worker(order("reactor", 3, "kanthal")));
        assertEquals("press", schedule.next(ids, "press"));
        schedule.observed("press", true, true);
        assertEquals("wire", schedule.next(ids, "press"));
        schedule.park(worker(order("press", 4, "kanthal")));
        var current = schedule.take("wire");
        assertEquals(Map.of(POWDER, 4), schedule.context(ids, "wire").earlier());
        assertEquals(Map.of(POWDER, 7), schedule.context(ids, "wire").others());
        schedule.observed("wire", false, false);
        assertEquals("press", schedule.next(ids, "wire"));
        var earlier = schedule.take("press");
        var run = new ActiveMachineRun(earlier.job().getPlan().stages.get(0), 0);
        schedule.hold("press", "hot", Map.of(POWDER, 4), List.of(run));
        assertEquals("wire", schedule.next(ids, "wire"));
        var context = schedule.context(ids, "wire");
        assertEquals(List.of(run), context.machines());
        assertTrue(context.held().contains(run));
        var dispatch = new MachineDispatch(current.job().getPlan(), new boolean[3], Map.of());
        dispatch.queueMachines(context.machines());
        assertTrue(dispatch.isOccupied(EBF.pos));
        var stock = new LinkedHashMap<>(Map.of(POWDER, 10));
        schedule.reserveEarlier(stock, ids, "wire");
        assertEquals(6, stock.get(POWDER));
        schedule.remove("press");
        assertTrue(schedule.context(ids, "wire").earlier().isEmpty());
    }

    @Test void personalToolDoesNotSuppressTheFirstWarehouseLookupOrCauseAnotherAfterBorrowing() {
        var tool = com.gtnhrts.production.recipe.GtCraftToolsTest.HAMMER;
        var plan = com.gtnhrts.production.recipe.GtCraftToolsTest.plan(1, Map.of(tool, 1,
                com.gtnhrts.production.recipe.GtCraftToolsTest.BLANK, 1), Map.of());
        assertTrue(plan.success);
        var stage = plan.stages.get(0);
        assertTrue(StageSupplies.preferBorrowed(stage, tool, 1, 1));
        assertFalse(StageSupplies.preferBorrowed(stage, tool, 2, 1));
        assertFalse(StageSupplies.preferBorrowed(stage, tool, 1, 0));
    }

    @Test void simultaneousOrdersForTheSameTargetOnlyCountTheirOwnDeliveries(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var shared = worker(order("press", 10, "kanthal")).order().sharingInventory();
        var first = shared.bind("first").receivedTarget(6);
        var second = shared.bind("second").receivedTarget(2);
        assertEquals(4, first.computeRemaining(8));
        assertEquals(8, second.computeRemaining(8));
        var file = dir.resolve("saved.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, second.checkpoint(true, List.of(), 5));
        var resumed = JobRecoveryManager.readSnapshot(file);
        assertEquals(8, resumed.computeRemaining(16));
        assertEquals(11, resumed.forEntry(13, Map.of()).computeRemaining(16));
    }

    @Test void eachInterruptedOrderHasItsOwnRecoveryProgress(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var world = dir.resolve("world_d0.properties").toFile();
        for (String id : List.of("press", "wire")) {
            var snapshot = worker(order(id, id.length(), "kanthal")).order();
            var file = JobRecoveryManager.orderFile(world, id);
            JobRecoveryManager.writeSnapshot(file, snapshot.checkpoint(true, List.of(FEED), 42));
        }
        for (String id : List.of("press", "wire")) {
            var loaded = JobRecoveryManager.readSnapshot(JobRecoveryManager.orderFile(world, id));
            assertEquals(id, loaded.entryId);
            assertEquals(id.length(), loaded.originalCount);
            assertEquals(List.of(FEED), loaded.inFlightMachines);
        }
        assertFalse(world.exists());
    }
}
