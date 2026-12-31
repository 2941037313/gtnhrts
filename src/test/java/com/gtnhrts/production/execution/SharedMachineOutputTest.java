package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SharedMachineOutputTest {
    private static final String MAP = "gt.recipe.macerator";
    private static final BlockPos3 CHEST = new BlockPos3(0, 64, 0);
    private static final ItemKey RAW = ItemKey.of("test:raw", 0);
    private static final ItemKey IRON = ItemKey.of("test:dust", 0);
    private static final ItemKey TIN = ItemKey.of("test:dust", 1);
    private final ProductionLineStore lines = ProductionLineStore.get();
    private final StorageAccessConfig access = StorageAccessConfig.get();
    private final Map<Integer, ActiveMachineRun> runs = new HashMap<>();

    @BeforeEach @AfterEach void clear() {
        lines.clearAllInMemory();
        access.clearMemory();
    }

    private WorldStation machine(int x, BlockPos3 output) {
        var station = WorldStation.gtMachine(CHEST.offset(x, 0, 1), MAP, "研磨机", 1, 301, -1);
        lines.putLine(ProductionLine.singleMachineProxy("m" + x, "研磨机", station.pos, List.of(),
                List.of(ProductionLine.PortBinding.generic(output, ProductionLine.PortRole.OUTPUT_PORT)), null));
        return station;
    }

    private PlannedStage stage(int index, WorldStation station, ItemKey target, RecipeStep.ItemAmount... extra) {
        var recipe = new RecipeStep("grind" + index, RecipeStep.Kind.GT_MACHINE, MAP, 1, -1, 100,
                List.of(IngredientSpec.consumed(RAW, 1)), List.of(), false, target, 1, List.of(extra));
        return new PlannedStage(index, recipe, station, 1, 1, Map.of(RAW, 1), List.of());
    }

    private MachineDispatch start(PlannedStage first, PlannedStage next) {
        var plan = ProductionPlan.ok(IRON, 2, List.of(first, next), Map.of(RAW, 2), Map.of(RAW, 2), null);
        var active = new ActiveMachineRun(first, 0);
        active.boundLine = lines.findSingleMachineProxy(first.station.pos);
        MachinePorts.bind(active, null, List.of());
        runs.put(0, active);
        return new MachineDispatch(plan, new boolean[2], runs);
    }

    private ActiveMachineRun bind(MachineDispatch dispatch, PlannedStage stage) {
        var run = new ActiveMachineRun(stage, 0);
        run.boundLine = lines.findSingleMachineProxy(stage.station.pos);
        dispatch.bindPorts(run, null, List.of());
        return run;
    }

    @Test void unboundOutputKeepsDepositsAndPriorByproductsSeparateFromNewProduction() {
        var station = machine(1, CHEST);
        lines.clearAllInMemory();
        var run = new ActiveMachineRun(stage(0, station, IRON, new RecipeStep.ItemAmount(TIN, 1)), 0);
        run.outputBoxes.put(CHEST, new ActiveMachineRun.OutputBox(station.pos, null, 6));
        run.priorByproducts.put(CHEST, new HashMap<>(Map.of(TIN, 3)));
        run.outputChestTransfer(CHEST, null, IRON, 5);
        run.outputChestTransfer(CHEST, null, TIN, -2);
        assertEquals(11, run.outputBoxes.get(CHEST).initialCount());
        assertEquals(1, run.priorByproducts.get(CHEST).get(TIN));
        assertEquals(0, run.collectedOutput);
    }

    @Test void normalTransfersChangeOldStockWithoutBeingCreditedAsProduction() {
        var a = machine(1, CHEST);
        var run = new ActiveMachineRun(stage(0, a, IRON, new RecipeStep.ItemAmount(TIN, 1)), 0);
        run.boundLine = lines.findSingleMachineProxy(a.pos);
        var side = CHEST.offset(1, 0, 0);
        run.baselineChestPartners.put(CHEST, side);
        run.baselineOutputSnapshot.put(CHEST, 8);
        run.lineBaselines.put(TIN, new HashMap<>(Map.of(CHEST, 2)));
        var schedule = new QueueSchedule();
        schedule.pause("one", List.of(run));
        var tracked = new java.util.LinkedHashSet<ActiveMachineRun>();
        schedule.addMachineRunsTo(tracked);
        assertEquals(java.util.Set.of(run), tracked);
        run.outputChestTransfer(side, CHEST, IRON, 16);
        assertEquals(24, run.baselineOutputSnapshot.get(CHEST));
        assertEquals(0, com.gtnhrts.production.lines.ProductionLineRecipeBridge.LineExecutionPolicy
                .computeClampableHarvest(run.boundLine.mode, 1, 24, run.baselineOutputSnapshot.get(CHEST)));
        run.outputChestTransfer(CHEST, side, IRON, -10);
        run.outputChestTransfer(CHEST, side, TIN, 1);
        run.outputChestTransfer(CHEST, side, RAW, 100);
        run.outputChestTransfer(CHEST, null, IRON, 4);
        assertEquals(14, run.baselineOutputSnapshot.get(CHEST));
        assertEquals(3, run.lineBaselines.get(TIN).get(CHEST));
        assertEquals(1, com.gtnhrts.production.lines.ProductionLineRecipeBridge.LineExecutionPolicy
                .computeClampableHarvest(run.boundLine.mode, 1, 15, run.baselineOutputSnapshot.get(CHEST)));
        assertEquals(0, run.collectedOutput);
    }

    @Test void differentProductsStayCompatibleWhenBindingAfterDispatch() {
        var a = machine(1, CHEST);
        var b = machine(2, CHEST);
        var tin = stage(1, b, TIN);
        var dispatch = start(stage(0, a, IRON), tin);
        assertSame(b, dispatch.findMachine(tin, CHEST, null, List.of(b), access));
        var second = bind(dispatch, tin);
        assertTrue(second.reservedDestinations.contains(CHEST));
        assertTrue(second.otherRunPorts.contains(CHEST), "不能把共用箱子当作无主的相邻输出");
        assertTrue(access.isPublicStationPermitted(b, CHEST));
        assertFalse(lines.isBlockedFromPublicDeposit(CHEST));
        assertTrue(access.isStorageWritable(CHEST, CHEST));
    }

    @Test void aPermissionChangeBetweenSelectionAndBindingStopsTheSecondFeed() {
        var a = machine(1, CHEST);
        var b = machine(2, CHEST);
        var tin = stage(1, b, TIN);
        var dispatch = start(stage(0, a, IRON), tin);
        assertSame(b, dispatch.findMachine(tin, CHEST, null, List.of(b), access));
        access.setTransferMode(CHEST, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertThrows(ClickReceipts.Hold.class, () -> bind(dispatch, tin));
        assertFalse(lines.isBlockedFromPublicDeposit(CHEST));
        assertFalse(access.isStorageReadable(CHEST, CHEST));
    }

    @Test void aPreviousTankCannotBeReusedAsASharedItemOutput() {
        var tank = new ProductionLine.PortBinding(CHEST, ProductionLine.PortRole.OUTPUT_PORT,
                java.util.Set.of(), "储罐", true);
        var a = ProductionLine.singleMachineProxy("tank", "流体", CHEST.offset(-2, 0, 0), List.of(), List.of(tank), null);
        lines.putLine(a);
        var b = machine(2, CHEST);
        var output = lines.findSingleMachineProxy(b.pos);
        assertTrue(a.conflictsWithBinding(CHEST, null, true));
        assertTrue(a.conflictsWithBinding(CHEST.offset(1, 0, 0), CHEST, true));
        assertFalse(access.isLinePortPermitted(output, CHEST));
        assertFalse(access.isLinePortPermitted(a, CHEST));
    }

    @Test void bothHalvesOfSharedOutputMustRemainReserved() throws Exception {
        var partner = CHEST.offset(1, 0, 0);
        var remember = StorageAccessConfig.class.getDeclaredMethod("rememberChestPartner", BlockPos3.class, BlockPos3.class);
        remember.setAccessible(true);
        remember.invoke(access, CHEST, partner);
        var a = machine(-1, CHEST);
        var b = machine(2, partner);
        var tin = stage(1, b, TIN);
        var dispatch = start(stage(0, a, IRON), tin);
        assertTrue(dispatch.reservedRunPorts().containsAll(List.of(CHEST, partner)));
        assertSame(b, dispatch.findMachine(tin, CHEST, null, List.of(b), access));
        assertTrue(bind(dispatch, tin).reservedDestinations.containsAll(List.of(CHEST, partner)));
        var iron = stage(1, b, IRON);
        assertNull(dispatch.findMachine(iron, CHEST, null, List.of(b), access));
        assertThrows(ClickReceipts.Hold.class, () -> bind(dispatch, iron));
        access.setRemoved(List.of(CHEST), true, true);
        assertThrows(ClickReceipts.Hold.class, () -> bind(dispatch, tin));
    }

    @Test void lastCheckStillRejectsMatchingProductsAndUnexpectedReservations() {
        var a = machine(1, CHEST);
        var b = machine(2, CHEST);
        var tin = stage(1, b, TIN);
        var dispatch = start(stage(0, a, IRON), tin);
        assertThrows(ClickReceipts.Hold.class, () -> bind(dispatch, stage(1, b, IRON)));
        assertThrows(ClickReceipts.Hold.class, () -> bind(dispatch,
                stage(1, b, TIN, new RecipeStep.ItemAmount(IRON, 1))));
        runs.get(0).outputBoxes.put(CHEST, new ActiveMachineRun.OutputBox(a.pos, null, 0));
        assertThrows(ClickReceipts.Hold.class, () -> bind(dispatch, tin));
    }

    @Test void sameItemWaitsThroughCollectionButIndependentMachineCanStillRun() {
        var a = machine(1, CHEST);
        var b = machine(2, CHEST);
        var c = machine(3, CHEST.offset(0, 0, 3));
        var next = stage(1, b, IRON);
        var dispatch = start(stage(0, a, IRON), next);
        assertTrue(access.isPublicStationPermitted(b, CHEST));
        assertNull(dispatch.findMachine(next, CHEST, null, List.of(a, b), access));
        assertTrue(dispatch.waitingForPeer);
        runs.get(0).baselineOutputSnapshot.put(CHEST, 8);
        runs.get(0).loadedOnce = true;
        assertSame(c, dispatch.findMachine(next, CHEST, null, List.of(a, b, c), access));
        runs.clear();
        dispatch.beginDispatch(300);
        assertSame(b, dispatch.findMachine(next, CHEST, null, List.of(b), access));
        assertFalse(dispatch.waitingForPeer);
    }

    @Test void differentProductsCanRunTogetherUnlessAByproductCouldBeCredited() {
        var a = machine(1, CHEST);
        var b = machine(2, CHEST);
        var tin = stage(1, b, TIN);
        var dispatch = start(stage(0, a, IRON), tin);
        assertSame(b, dispatch.findMachine(tin, CHEST, null, List.of(b), access));
        var withIron = stage(1, b, TIN, new RecipeStep.ItemAmount(IRON, 1));
        assertNull(dispatch.findMachine(withIron, CHEST, null, List.of(b), access));
        var withTin = stage(0, a, IRON, new RecipeStep.ItemAmount(TIN, 1));
        assertNull(start(withTin, tin).findMachine(tin, CHEST, null, List.of(b), access));
    }
}
