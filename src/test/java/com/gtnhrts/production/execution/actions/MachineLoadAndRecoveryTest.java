package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction.OffloadDecision.*;
import static com.gtnhrts.production.execution.actions.MachineRecoveryHarvestAction.nextOffloadStep;
import static org.junit.jupiter.api.Assertions.*;

class MachineLoadAndRecoveryTest {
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
