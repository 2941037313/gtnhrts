package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction.OffloadDecision.*;
import static com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction.canReinspect;
import static com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction.nextOffloadStep;
import static org.junit.jupiter.api.Assertions.*;

class MachineLoadAndRecoveryTest {
    @Test
    void aDifferentFluidOnlyRequiresClearingWhenTheCurrentInputHasNoCompatibleSlot() {
        var pos = new BlockPos3(8, 65, 10);
        var station = WorldStation.gtMachine(pos, "gt.recipe.assembler", "Assembler", 1, 1, -1);
        var recipe = new RecipeStep("cable", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(), List.of(), false, ItemKey.of("test:cable"), 1, List.of());
        var rubber = ItemKey.fluid("molten.rubber");
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(
                0, recipe, station, 1, 1, Map.of(rubber, 144), List.of()), 0);
        assertFalse(MachineProcessAction.needsInputSpace(run, name -> true)); // empty slot
        assertFalse(MachineProcessAction.needsInputSpace(run, "molten.rubber"::equals));
        assertTrue(MachineProcessAction.needsInputSpace(run, "molten.plastic"::equals));
        assertTrue(MachineProcessAction.canClearInput(run, true, 2));
        assertFalse(MachineProcessAction.canClearInput(run, false, 0));
        assertFalse(MachineProcessAction.canClearInput(run, true, 3));
        var input = ProductionLine.PortBinding.generic(pos.up(), ProductionLine.PortRole.INPUT_PORT);
        run.boundLine = ProductionLine.singleMachineProxy("a", "Assembler", pos, List.of(input), List.of(), null);
        assertFalse(MachineProcessAction.canClearInput(run, true, 0));
        run.boundLine = null;
        run.remainingFluidsToLoad.put(rubber, 0);
        assertFalse(MachineProcessAction.needsInputSpace(run, name -> false));
    }

    @Test
    void losingTheCompressorAfterAnAcknowledgedStackOnlyReopensTheSameMachine() {
        Object server = new Object(), compressor = new Object();
        assertEquals(12, MachineRecoveryHarvestAction.received(12, 0, 0, 12));
        assertTrue(canReinspect(0, false, true, server, server, compressor, compressor));
        assertTrue(canReinspect(1, false, true, server, server, compressor, compressor));
        assertFalse(canReinspect(2, false, true, server, server, compressor, compressor));
        assertEquals(0, MachineRecoveryHarvestAction.received(0, 0, 12, 12));
        assertFalse(canReinspect(0, true, true, server, server, compressor, compressor));
        assertFalse(canReinspect(0, false, false, server, server, compressor, compressor));
        assertFalse(canReinspect(0, false, true, server, new Object(), compressor, compressor));
        assertFalse(canReinspect(0, false, true, server, server, compressor, new Object()));
        assertFalse(canReinspect(0, false, true, server, server, null, null));
    }

    @Test
    void partialMergeDoesNotSendThePlayerBackToTheMachineWithAFullInventory() {
        assertEquals(TRY_STORAGE, nextOffloadStep(0, 0, 0));
        assertEquals(TRY_STORAGE, nextOffloadStep(0, 0, 1));
        assertEquals(RESUME, nextOffloadStep(0, 1, 2));
    }

    @Test
    void rejectedDepositsAreBoundedButTheLastChestMayStillFreeASlot() {
        assertEquals(STOP, nextOffloadStep(0, 0, 4));
        assertEquals(RESUME, nextOffloadStep(0, 1, 4));
        assertEquals(STOP, nextOffloadStep(2, 2, 0));
    }

    @Test
    void aluminiumBatchOnlyNeedsTheOneDustTheBusReturned() {
        var alumina = ItemKey.of("test:alumina");
        var cryolite = ItemKey.of("test:cryolite");
        var needed = new HashMap<>(Map.of(alumina, 160, cryolite, 80));
        var bus = new MultiblockProcessAction.BusLoadProgress();

        assertEquals(63, bus.record(needed, alumina, 64, 160, 97));
        assertEquals(64, bus.record(needed, alumina, 64, 97, 33));
        assertEquals(32, bus.record(needed, alumina, 32, 33, 1));
        assertEquals(1, needed.get(alumina));
        assertEquals(80, needed.get(cryolite));
        assertEquals(1, bus.record(needed, alumina, 1, 1, 0));
        assertEquals(0, needed.get(alumina));
    }

    @Test
    void unrelatedInventoryChangesCannotCreditMoreThanRequestedOrOutstanding() {
        var dust = ItemKey.of("test:dust");
        var needed = new HashMap<>(Map.of(dust, 10));
        var bus = new MultiblockProcessAction.BusLoadProgress();

        assertEquals(4, bus.record(needed, dust, 4, 64, 48));
        assertEquals(6, bus.record(needed, dust, 16, 48, 32));
        assertEquals(0, needed.get(dust));
    }

    @Test
    void repeatedRejectionsStopWithoutConsumingDemandAndProgressResetsTheCounter() {
        var dust = ItemKey.of("test:dust");
        var needed = new HashMap<>(Map.of(dust, 8));
        var bus = new MultiblockProcessAction.BusLoadProgress();

        assertEquals(0, bus.record(needed, dust, 8, 8, 8));
        assertEquals(0, bus.record(needed, dust, 8, 8, 9));
        assertEquals(7, bus.record(needed, dust, 8, 8, 1));
        assertEquals(0, bus.record(needed, dust, 1, 1, 1));
        assertEquals(0, bus.record(needed, dust, 1, 1, 1));
        assertFalse(bus.stalled());
        assertEquals(0, bus.record(needed, dust, 1, 1, 1));
        assertTrue(bus.stalled());
        assertEquals(1, needed.get(dust));
    }
}
