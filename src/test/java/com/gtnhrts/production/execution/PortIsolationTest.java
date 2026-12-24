package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PortIsolationTest {
    private static final BlockPos3 ORIGIN = new BlockPos3(0, 65, 0);
    private static final ItemKey INPUT = ItemKey.of("test:ore");
    private static final ItemKey OUTPUT = ItemKey.of("test:dust");
    private static final ItemKey EXTRA = ItemKey.of("test:tiny");
    private static final String MAP = "gt.recipe.macerator";

    private static WorldStation machine(int x, BlockPos3 feed, BlockPos3 out) {
        BlockPos3 p = ORIGIN.offset(x, 0, 0);
        return WorldStation.gtMultiblock(p, MAP, "Mill", 3, 104, 0, false, List.of("gt:out_slots=2"),
                List.of(feed), List.of(out), List.of(p.offset(0, 1, 2)), List.of(p.offset(0, 1, 3)));
    }

    private static PlannedStage stage(WorldStation machine, int index) {
        var recipe = new RecipeStep("mill", RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, 300,
                List.of(IngredientSpec.consumed(INPUT, 1)), null, false, OUTPUT, 3,
                List.of(new RecipeStep.ItemAmount(EXTRA, 1)));
        return new PlannedStage(index, recipe, machine, 4, 11, Map.of(INPUT, 4), List.of());
    }

    @Test void aSingleBlockPlanCannotRerouteToAnOccupiedMultiblockBus(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var single = WorldStation.gtMachine(ORIGIN, MAP, "single", 1, 100, -1);
        var feed = ORIGIN.offset(2, 0, 1);
        var first = machine(1, feed, ORIGIN.offset(1, 0, 3));
        var peer = machine(3, feed, ORIGIN.offset(3, 0, 3));
        var other = machine(5, ORIGIN.offset(5, 0, 1), ORIGIN.offset(5, 0, 3));
        var active = new ActiveMachineRun(stage(first, 0), 0);
        var next = stage(single, 1);
        var plan = ProductionPlan.ok(OUTPUT, 22, List.of(active.stage, next), Map.of(), Map.of(), null);
        var running = new LinkedHashMap<Integer, ActiveMachineRun>();
        running.put(0, active);
        var dispatch = new MachineDispatch(plan, new boolean[2], running);
        assertNull(dispatch.findMachine(next, ORIGIN, null, List.of(peer), access));
        assertTrue(dispatch.waitingForPeer);
        assertSame(other, dispatch.findMachine(next, ORIGIN, null, List.of(peer, other), access));
        active.collectedOutput = active.stage.expectedOutputCount;
        assertNull(dispatch.findMachine(next, ORIGIN, null, List.of(peer), access));
        running.clear();
        dispatch.beginDispatch(20);
        assertSame(peer, dispatch.findMachine(next, ORIGIN, null, List.of(peer), access));
    }

    @Test void aliasesAreReservedTogetherAndRoleChangesAreRejected() {
        var feed = ORIGIN.offset(0,0,1);
        var out = ORIGIN.offset(0,0,2);
        var first = machine(1, feed, out);
        var second = machine(2, feed, out);
        var wrong = machine(3, out, ORIGIN.offset(3,0,5));
        assertTrue(MachinePorts.conflictingRoles(List.of(first, second)).isEmpty());
        assertEquals(Set.of(out), MachinePorts.conflictingRoles(List.of(first, wrong)));
        var run = new ActiveMachineRun(stage(first, 0), 0);
        MachinePorts.bind(run, null, List.of(first, second));
        assertTrue(run.externalControllers.containsKey(second.pos));
        assertTrue(run.externalOutputPorts.contains(out));
        var chest = ORIGIN.offset(0, 1, 5);
        var otherHalf = chest.offset(1, 0, 0);
        run.outputBoxes.put(chest, new ActiveMachineRun.OutputBox(out, otherHalf, 3));
        var held = new java.util.HashSet<BlockPos3>();
        MachinePorts.reserve(run, held);
        assertTrue(held.containsAll(List.of(chest, otherHalf, first.pos, out, feed)));
    }

    @Test void parentAndByproductCannotExceedTheSameGroupBudget() {
        var out = ORIGIN.offset(3, 0, 4);
        var first = machine(1, ORIGIN.offset(1,0,1), out);
        var second = machine(2, ORIGIN.offset(2,0,1), out);
        var run = new ActiveMachineRun(stage(first, 0), 0);
        run.parallel = new MultiblockBatch(run.stage, List.of(first, second));
        MachinePorts.bind(run, null, List.of(first, second));
        assertTrue(run.sharedOutputPorts.contains(out));
        assertTrue(run.externalOutputPorts.isEmpty());
        assertFalse(run.canCollectWholeStack(out, 12));
        run.recordEmptyBeforeLoad(out);
        assertTrue(run.canCollectWholeStack(out, 12)); // 4 x 3 is a legal rounded batch.
        assertFalse(run.canCollectWholeStack(out, 13));
        assertFalse(run.canCollectWholeStack(first.pos, 1));
        run.collectedOutput = 11;
        assertFalse(run.mayClearRemainder(out, INPUT, 1));
        assertTrue(run.mayClearRemainder(out, OUTPUT, 1));
        run.creditCleanup(OUTPUT, 1);
        assertFalse(run.mayClearRemainder(out, OUTPUT, 1));
        assertEquals(4, run.expectedSolidByproducts().get(EXTRA));
        run.creditCleanup(EXTRA, 3);
        assertFalse(run.mayClearRemainder(out, EXTRA, 2));
        assertTrue(run.mayClearRemainder(out, EXTRA, 1));
    }

    @Test void repeatedPrimaryOutputSlotsAndRetriesShareOnePhysicalLimit() {
        var out = ORIGIN.offset(1, 0, 3);
        var station = machine(1, ORIGIN.offset(1, 0, 1), out);
        var recipe = new RecipeStep("double", RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, 300,
                List.of(IngredientSpec.consumed(INPUT, 1)), null, false, OUTPUT, 3,
                List.of(new RecipeStep.ItemAmount(OUTPUT, 1), new RecipeStep.ItemAmount(EXTRA, 2)));
        var run = new ActiveMachineRun(new PlannedStage(0, recipe, station, 2, 6, Map.of(INPUT, 2), List.of()), 0);
        run.recordEmptyBeforeLoad(out);
        assertEquals(4, run.primaryPerBatch());
        assertEquals(Map.of(EXTRA, 4), run.expectedSolidByproducts());
        assertTrue(run.canCollectWholeStack(out, 8));
        assertFalse(run.exceedsPhysicalYield(8));
        assertTrue(run.exceedsPhysicalYield(9));
        run.recordRetryBatches(1);
        run.collectedOutput = 8;
        assertTrue(run.canCollectWholeStack(out, 4));
        assertFalse(run.canCollectWholeStack(out, 5));
        assertFalse(run.exceedsPhysicalYield(4));
        assertTrue(run.exceedsPhysicalYield(5));
        assertEquals(Map.of(EXTRA, 6), run.expectedSolidByproducts());
    }

    @Test void wrongOrOversizedBusReceiptNeverConsumesAnotherMembersQuota() {
        var first = machine(1, ORIGIN.offset(1,0,1), ORIGIN.offset(1,0,5));
        var second = machine(2, ORIGIN.offset(2,0,1), ORIGIN.offset(2,0,5));
        var stage = stage(first, 0);
        var group = new MultiblockBatch(stage, List.of(first, second));
        assertThrows(ClickReceipts.Hold.class, () -> group.accepted(first.inputBuses.get(0), INPUT, 3));
        assertThrows(ClickReceipts.Hold.class, () -> group.accepted(first.outputBuses.get(0), INPUT, 1));
        assertEquals(2, group.limit(first.inputBuses.get(0), INPUT, 4));
        assertEquals(2, group.limit(second.inputBuses.get(0), INPUT, 4));
        assertThrows(IllegalArgumentException.class, () -> new MultiblockBatch(stage, List.of(first, first)));
    }
}
