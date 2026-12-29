package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.MachineTransfer.Containers;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.execution.actions.MachineTransfer.confirmedFluid;
import static com.gtnhrts.production.execution.actions.MachineTransfer.solidAmount;
import static org.junit.jupiter.api.Assertions.*;

class MachineTransferTest {
    @Test
    void onlyUnusedIdleUnboundMachinesWithoutASpareCanLendTheirInputs() {
        assertTrue(MachineProcessAction.allowDisplacement(false, false, false, false));
        assertFalse(MachineProcessAction.allowDisplacement(false, false, false, true));
        assertFalse(MachineProcessAction.allowDisplacement(true, false, false, false));
        assertFalse(MachineProcessAction.allowDisplacement(false, true, false, false));
        assertFalse(MachineProcessAction.allowDisplacement(false, false, true, false));
    }

    @Test
    void displacedStacksAndLiquidsCannotUseTheFastMachineException() {
        assertEquals(0, solidAmount(12, 12, 0, 12, true, false));
        assertEquals(0, solidAmount(12, 12, 11, 12, true, false));
        assertEquals(12, solidAmount(12, 12, 12, 12, true, false));
        assertFalse(confirmedFluid(50_000, 49_999, true, true, true));
        assertTrue(confirmedFluid(50_000, 50_000, true, true, true));
    }

    @Test
    void secondFurnaceNeedsItsOwnInventoryGainEvenAfterShiftAcceptance() {
        int previous = solidAmount(2, 2, 2, 2, true, true);
        assertEquals(2, previous);
        int bag = 2;
        for (int tick = 1; tick <= 40; tick++) {
            assertEquals(0, solidAmount(1, bag - previous, 1, 1, true, true));
            assertEquals(tick == 20, MachineTransfer.rereadOutput(tick, 1, 1, 1, bag - previous, true));
        }
        bag = 3;
        assertFalse(MachineTransfer.rereadOutput(20, 1, 1, 1, bag - previous, true));
        assertEquals(1, solidAmount(1, bag - previous, 1, 1, true, true));
        assertEquals(0, solidAmount(1, 2, 1, 1, true, true));
    }

    @Test
    void reinspectionIsOnlyForAConfirmedWholeOutputWithAMissingBagUpdate() {
        assertTrue(MachineTransfer.rereadOutput(20, 4, 4, 4, 2, true));
        assertFalse(MachineTransfer.rereadOutput(20, 4, 4, 4, 0, false));
        assertFalse(MachineTransfer.rereadOutput(20, 4, 0, 0, 0, true));
        assertFalse(MachineTransfer.rereadOutput(20, 4, 2, 4, 0, true));
        assertFalse(MachineTransfer.rereadOutput(20, 4, 4, 3, 0, true));
        assertFalse(MachineTransfer.rereadOutput(20, 4, 4, 4, -1, true));
        assertFalse(MachineTransfer.rereadOutput(20, 4, 4, 4, 5, true));
    }

    @Test void onlyConfirmedWholeStackTopUpsCanSpendThePredictedReturn() {
        assertEquals(50, solidAmount(44, 50, 44, 44, true, true, 64));
        assertEquals(50, solidAmount(44, 50, -20, 44, true, true, 64));
        assertEquals(64, solidAmount(44, 64, 44, 44, true, true, 64));
        assertEquals(0, solidAmount(44, 50, 44, 44, false, true, 64));
        assertEquals(0, solidAmount(44, 50, 44, 44, true, false, 64));
        assertEquals(0, solidAmount(44, 50, 44, 43, true, true, 64));
        assertEquals(0, solidAmount(44, 50, 45, 44, true, true, 64));
        assertEquals(0, solidAmount(44, 50, 44, 44, true, true, 49));
        assertEquals(0, solidAmount(44, 65, 44, 44, true, true, 64));
        assertEquals(0, solidAmount(44, -1, 44, 44, true, true, 64));
    }

    @Test
    void neitherOneEndpointNorAnOversizedGainCreditsAnItem() {
        // A different source put the same product in the bag. The clicked output did not change.
        assertEquals(0, solidAmount(8, 8, 0, 0, true, true));
        assertEquals(0, solidAmount(8, 0, 8, 8, true, true));
        assertEquals(0, solidAmount(8, 9, 9, 8, true, true));
        assertEquals(0, solidAmount(8, 3, 5, 0, true, true));
        assertEquals(3, solidAmount(8, 3, 3, 3, true, true));
    }

    @Test
    void immediateConsumptionAndReplenishmentRequireTheAcceptedClickOnTheActualSlot() {
        assertEquals(8, solidAmount(8, 8, 0, 8, true, true));
        assertEquals(8, solidAmount(8, 8, -3, 8, true, true));
        assertEquals(0, solidAmount(8, 8, -3, 8, false, true));
        assertEquals(0, solidAmount(8, 8, 0, 4, true, true));
        assertEquals(0, solidAmount(8, 8, 8, 4, true, true));
        assertEquals(0, solidAmount(8, 8, 0, 8, true, false)); // Tools must stay installed.
        assertEquals(8, solidAmount(8, 8, 8, 0, false, true)); // Both sides match on reopen.
    }

    @Test
    void unrelatedLiquidAndMissingEmptyContainersNeverConstituteAPour() {
        var before = new Containers(64, 0, 0, 66000);
        assertEquals(0, before.transferred(new Containers(64, 0, 0, 65000), true, 1000, 1, 1000, false));
        assertEquals(0, before.transferred(new Containers(63, 0, 0, 65000), true, 1000, 1, 1000, false));
        assertEquals(0, before.transferred(new Containers(63, 1, 0, 64000), true, 1000, 1, 1000, false));
        assertEquals(1000, before.transferred(new Containers(63, 1, 0, 65000), true, 1000, 1, 1000, false));
        // A tank with room for 32 units accepts only half a full-stack pour.
        assertEquals(32000, before.transferred(new Containers(32, 32, 0, 34000), true, 1000, 64, 1000, true));
    }

    @Test
    void previousDeliveryCannotAcknowledgeANewRightClickEvenAfterReopening() {
        var before = new Containers(10, 3, 3000, 3000);
        var one = new Containers(9, 4, 4000, 4000);
        assertEquals(1000, before.transferred(one, false, 0, 1, 1000, false));
        assertEquals(0, before.transferred(one, false, 0, 2, 1000, false));
        var both = new Containers(8, 5, 5000, 5000);
        assertEquals(0, before.transferred(both, false, 0, 1, 1000, false));
        assertEquals(2000, before.transferred(both, false, 0, 2, 1000, false));
    }

    @Test
    void variableCarriersCountOnlyTheChangeInFillLevel() {
        var before = new Containers(1, 1, 1000, 1144);
        var full = new Containers(0, 2, 2000, 2000);
        assertEquals(856, before.transferred(full, false, 144, 1, 856, false));
        assertEquals(0, before.transferred(full, false, 144, 1, 855, false));
        var bulk = new Containers(1, 0, 0, 64000);
        var partial = new Containers(0, 1, 32000, 32000);
        assertEquals(32000, bulk.transferred(partial, true, 64000, 1, 64000, true));
    }

    @Test
    void refillRequiresObservedConversionAndCleanupRequiresBothSides() {
        assertFalse(confirmedFluid(0, 1000, true, false, false));
        assertFalse(confirmedFluid(1000, 0, false, false, false));
        assertTrue(confirmedFluid(1000, 0, true, false, false));
        assertTrue(confirmedFluid(1000, -1000, true, false, false));
        assertFalse(confirmedFluid(1000, 0, true, true, false));
        assertFalse(confirmedFluid(1000, 2000, true, false, false));
        assertTrue(confirmedFluid(1000, 1000, false, true, false));
        assertTrue(confirmedFluid(1000, 2000, true, false, true));
        assertFalse(confirmedFluid(1000, 2000, false, false, true));
        assertFalse(confirmedFluid(1000, 2000, true, true, true));
    }
}
