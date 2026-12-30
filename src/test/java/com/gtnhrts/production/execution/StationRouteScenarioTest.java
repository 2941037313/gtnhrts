package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.MultiblockProcessAction.HatchOrderPolicy;
import com.gtnhrts.production.execution.actions.IExecutionStep.PreLoadFailure;
import com.gtnhrts.production.execution.actions.MultiblockProcessAction.Mode;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StationRouteScenarioTest {
    private static final BlockPos3 FEET = new BlockPos3(0, 86, 0);
    private static final String MACERATOR = "gt.recipe.macerator";
    private static final ItemKey LOG = ItemKey.of("minecraft:log", 0);
    private static final ItemKey DUST = ItemKey.of("gregtech:wood_dust", 0);

    private static WorldStation grinder(int x) {
        BlockPos3 pos = new BlockPos3(x, 104, 4);
        return new WorldStation(pos, StationType.GT_MULTIBLOCK, MACERATOR, "大型蒸汽研磨机", 1, 31041, -1,
                0, false, List.of("gt:out_slots=1"), List.of(pos.offset(-1,-1,0)), List.of(pos.offset(1,-1,0)),
                List.of(pos.offset(0,-1,1)), List.of());
    }

    private static PlannedStage stage(WorldStation station, int index) {
        var recipe = new RecipeStep("gt:macerate_wood", RecipeStep.Kind.GT_MACHINE, MACERATOR, 1, -1,
                400, List.of(IngredientSpec.consumed(LOG, 1)), List.of(), false, DUST, 6, List.of());
        return new PlannedStage(index, recipe, station, 2, 12, Map.of(LOG, 2), List.of());
    }

    @Test void exhaustDistinctInputBusesBeforeLeavingTheController() {
        var first = new BlockPos3(1,103,2);
        var second = first.offset(1,0,0);
        var ordered = HatchOrderPolicy.orderNearestNeighbor(List.of(second, first, first), FEET);
        assertEquals(first, ordered.get(0));
        int next = HatchOrderPolicy.nextUntriedBus(ordered, 0);
        assertEquals(second, ordered.get(next));
        assertEquals(-1, HatchOrderPolicy.nextUntriedBus(ordered, next));
        assertEquals(-1, HatchOrderPolicy.nextUntriedBus(List.of(first), 0));
    }

    @Test void unreachableSteamGrinderNoLongerRetiresAccessibleSingleBlock(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var multi = grinder(1);
        var single = WorldStation.gtMachine(FEET.offset(2,0,0), MACERATOR, "基础研磨机", 1, 301, -1);
        var stations = List.of(single,multi);
        var step = stage(multi,0);
        var plan = ProductionPlan.ok(DUST,12,List.of(step),step.consumedInputs,step.consumedInputs,null);
        var dispatch = new MachineDispatch(plan,new boolean[1],new HashMap<>());
        assertSame(multi,dispatch.findMachine(step,FEET,null,stations,access));

        assertTrue(dispatch.excludeUnreachable(new ActiveMachineRun(step,multi,0),FEET,stations,access));
        dispatch.beginDispatch(100);
        assertSame(single,dispatch.findMachine(step,FEET,null,stations,access));
        assertFalse(dispatch.routeFailed(stage(multi,1),multi.pos));
        access.setMachineRule(single.pos,StorageAccessConfig.MachineRule.BLACKLIST);
        assertNull(dispatch.findMachine(step,FEET,null,stations,access));
        dispatch.resetRoutes();
        assertSame(multi,dispatch.findMachine(step,FEET,null,stations,access));
    }

    @Test void noLoopWhenBothControllersFailAndOtherPeersAreProtectedOrIncompatible(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var first = grinder(1);
        var second = grinder(6);
        var protectedStation = grinder(11);
        var compressor = WorldStation.gtMachine(FEET.offset(1,0,0), "gt.recipe.compressor", "压缩机", 1, 301, -1);
        var stations = List.of(first,second,protectedStation,compressor);
        access.setMachineRule(protectedStation.pos,StorageAccessConfig.MachineRule.BLACKLIST);
        var step = stage(first,0);
        var plan = ProductionPlan.ok(DUST,12,List.of(step),step.consumedInputs,step.consumedInputs,null);
        var dispatch = new MachineDispatch(plan,new boolean[1],new HashMap<>());
        assertTrue(dispatch.excludeUnreachable(new ActiveMachineRun(step,first,0),FEET,stations,access));
        assertSame(second,dispatch.findMachine(step,FEET,null,stations,access));
        assertFalse(dispatch.excludeUnreachable(new ActiveMachineRun(step,second,100),FEET,stations,access));
        dispatch.beginDispatch(300);
        assertNull(dispatch.findMachine(step,FEET,null,stations,access));
        assertFalse(dispatch.waitingForPeer);
    }

    @Test void failedParallelMemberDoesNotExcludeTheMainController(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var main = grinder(1);
        var failed = grinder(2);
        var stations = List.of(main, failed);
        var stage = stage(main, 0);
        var plan = ProductionPlan.ok(DUST, 12, List.of(stage), stage.consumedInputs, stage.consumedInputs, null);
        var dispatch = new MachineDispatch(plan, new boolean[1], new HashMap<>());
        var run = new ActiveMachineRun(stage, main, 0);
        assertTrue(dispatch.excludeUnreachable(run, failed, FEET, stations, access));
        assertTrue(dispatch.routeFailed(stage, failed.pos));
        assertSame(main, dispatch.findMachine(stage, FEET, null, stations, access));
    }

    @Test void unreadControllerYieldsThenCanBeSelectedAgainWithoutInventingNoPath(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var first = grinder(1);
        var peer = grinder(8);
        var step = stage(first, 0);
        var plan = ProductionPlan.ok(DUST, 12, List.of(step), step.consumedInputs, step.consumedInputs, null);
        var dispatch = new MachineDispatch(plan, new boolean[1], new HashMap<>());
        var run = new ActiveMachineRun(step, 0);
        var both = List.of(first, peer);
        String missing = "未收到控制器读数 @" + first.pos;
        assertTrue(dispatch.retryBeforeLoad(run, first, PreLoadFailure.UNREAD, missing, 10, FEET, both, access));
        dispatch.beginDispatch(69);
        assertSame(peer, dispatch.findMachine(step, FEET, null, both, access));
        assertNull(dispatch.findMachine(step, FEET, null, List.of(first), access));
        assertEquals(missing, dispatch.waitingForReading());
        assertFalse(dispatch.routeFailed(step, first.pos));
        dispatch.beginDispatch(70);
        assertSame(first, dispatch.findMachine(step, FEET, null, both, access));
        assertTrue(dispatch.retryBeforeLoad(run, peer, PreLoadFailure.MACHINE, "switch off", 90, FEET, both, access));
        assertSame(first, dispatch.findMachine(step, FEET, null, both, access));
        assertFalse(dispatch.retryBeforeLoad(run, first, PreLoadFailure.UNREAD, missing, 100, FEET, both, access));
        assertFalse(dispatch.routeFailed(step, first.pos));
        assertFalse(dispatch.routeFailed(step, peer.pos));
        assertNull(dispatch.findMachine(step, FEET, null, both, access));
        dispatch.resetRoutes();
        assertSame(first, dispatch.findMachine(step, FEET, null, both, access));
    }

    @Test void neverRerouteAfterTouchingInputsOrOnCollection() {
        var run = new ActiveMachineRun(stage(grinder(1),0),0);
        assertTrue(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,false,false));
        assertFalse(HatchOrderPolicy.canReroute(Mode.COLLECT_OR_TOPUP,run,false,false));
        assertFalse(HatchOrderPolicy.canReroute(Mode.FULL,run,false,false));
        assertFalse(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,true,false));
        assertFalse(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,false,true));
        run.remainingItemsToLoad.put(LOG,1);
        assertFalse(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,false,false));
        run.remainingItemsToLoad.put(LOG,2);
        run.loadedOnce = true;
        assertFalse(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,false,false));
        run.loadedOnce = false;
        run.everSawActivity = true;
        assertFalse(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,false,false));
        run.everSawActivity = false;
        run.recordPouredInputFluid("water",100);
        assertFalse(HatchOrderPolicy.canReroute(Mode.LOAD_ONLY,run,false,false));
    }

    @Test void occupiedSingleBlockYieldsToCompatiblePeerThenWaitsUntilCooldownEnds(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("stations.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        var near = WorldStation.gtMachine(FEET.offset(1,0,0), MACERATOR, "A", 1, 301, -1);
        var far = WorldStation.gtMachine(FEET.offset(9,0,0), MACERATOR, "B", 1, 301, -1);
        var other = WorldStation.gtMachine(FEET.offset(2,0,0), "gt.recipe.compressor", "C", 1, 302, -1);
        var machines = List.of(near, far, other);
        var step = stage(near, 0);
        var plan = ProductionPlan.ok(DUST,12,List.of(step),step.consumedInputs,step.consumedInputs,null);
        var dispatch = new MachineDispatch(plan, new boolean[1], new HashMap<>());
        dispatch.beginDispatch(10);
        assertSame(near, dispatch.findMachine(step, FEET, null, machines, access));
        dispatch.deferOccupied(near, 20, "unrelated input");
        dispatch.beginDispatch(21);
        assertSame(far, dispatch.findMachine(step, FEET, null, machines, access));
        assertFalse(dispatch.waitingForPeer);
        dispatch.deferOccupied(far, 120, "busy");
        dispatch.beginDispatch(219);
        assertNull(dispatch.findMachine(step, FEET, null, machines, access));
        assertTrue(dispatch.waitingForPeer);
        assertFalse(dispatch.routeFailed(step, near.pos));
        dispatch.beginDispatch(220);
        assertSame(near, dispatch.findMachine(step, FEET, null, machines, access));
        assertFalse(dispatch.waitingForPeer);
    }
}
