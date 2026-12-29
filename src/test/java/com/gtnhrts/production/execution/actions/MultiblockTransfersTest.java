package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.MultiblockTransfers.Circuit;
import com.gtnhrts.production.execution.actions.MultiblockTransfers.Port;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.MultiblockTransfers.*;
import static org.junit.jupiter.api.Assertions.*;

class MultiblockTransfersTest {
    private static final BlockPos3 FEED = new BlockPos3(1, 64, 1);
    private static final BlockPos3 DRAIN = new BlockPos3(1, 67, 1);

    private static WorldStation furnace(int x) {
        return furnace(x, new BlockPos3(x, 64, 1));
    }

    private static WorldStation furnace(int x, BlockPos3 hatch) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 64, 0), "gt.recipe.blastfurnace", "EBF",
                3, 1000, 2801, false, List.of(), List.of(FEED), List.of(new BlockPos3(x, 64, 2)),
                List.of(hatch), List.of(DRAIN));
    }

    @Test void fourFurnacesCanClearOldOxygenOnlyAtAnIdleInputOwnedByThisOrder() {
        var first = new BlockPos3(-1, 64, 1);
        var second = new BlockPos3(3, 64, 1);
        var a = furnace(0, first);
        var b = furnace(2, first);
        var c = furnace(4, second);
        var d = furnace(6, second);
        var members = List.of(a, b, c, d);
        var bound = java.util.Set.of(a.pos, b.pos);
        assertTrue(idleInputOwners(members, first, bound, ignored -> true));
        assertTrue(idleInputOwners(members, first, bound, m -> m != d));
        assertFalse(idleInputOwners(members, first, bound, m -> m != b));
        assertFalse(idleInputOwners(List.of(a, c, d), first, bound, ignored -> true));
        assertFalse(idleInputOwners(members, DRAIN, bound, ignored -> true));
        assertTrue(matchedFluid(1000, 1000, 1000, 1000, false, true, false, 0));
        assertFalse(matchedFluid(1000, 1000, 1000, 0, false, true, false, 0));
    }

    @Test void controllerNeverActsAsItsOwnOrAnotherMachinesPort() {
        var left = furnace(0);
        var right = furnace(2);
        var stale = WorldStation.gtMultiblock(left.pos, left.machineId, "EBF", 3, 1000, 2801, false,
                List.of(), List.of(left.pos, right.pos, FEED), List.of(), List.of(), List.of());
        var members = List.of(stale, right);
        assertFalse(attached(stale, left.pos, Port.INPUT_BUS));
        assertFalse(verifiedOwners(members, right.pos, Port.INPUT_BUS, member -> true));
        assertTrue(verifiedOwners(members, FEED, Port.INPUT_BUS, member -> true));
    }

    @Test void openingBarrelChangesOnlyLidBit() {
        for (int face = 0; face < 6; face++) {
            assertTrue(OpeningInventory.sameBarrelState(face, face | 8));
            assertTrue(OpeningInventory.sameBarrelState(face | 8, face));
            assertTrue(OpeningInventory.sameBarrelState(face, face));
            assertFalse(OpeningInventory.sameBarrelState(face, (face ^ 1) | 8));
        }
    }

    @Test void recoveryChecksAllOwnersBeforeTouchingACommonPort() {
        var first = furnace(0);
        var second = furnace(2);
        var members = List.of(first, second);
        assertEquals(Port.INPUT_BUS, MachineRecoveryHarvestAction.role(members, FEED));
        assertEquals(Port.OUTPUT_HATCH, MachineRecoveryHarvestAction.role(members, DRAIN));
        assertNull(MachineRecoveryHarvestAction.role(members, first.outputBuses.get(0)));
        assertTrue(MachineRecoveryHarvestAction.otherOwner(FEED, List.of(first), members));
        assertFalse(MachineRecoveryHarvestAction.otherOwner(FEED, members, members));
        assertFalse(MachineRecoveryHarvestAction.otherOwner(first.outputBuses.get(0), List.of(first), members));
    }

    @Test void sharedRecoveryCannotSkipAWorkingOrNewlyRefilledPort() {
        int ticks = 0;
        for (int i = 0; i < 11; i++) ticks = MachineRecoveryHarvestAction.nextEmptyTicks(ticks, false, true);
        assertEquals(11, ticks);
        assertEquals(0, MachineRecoveryHarvestAction.nextEmptyTicks(ticks, true, true));
        assertEquals(0, MachineRecoveryHarvestAction.nextEmptyTicks(ticks, false, false));
        assertEquals(12, MachineRecoveryHarvestAction.nextEmptyTicks(ticks, false, true));
    }

    @Test void reusedWindowNumberOrPlayerHandoffCannotSettleOldTransfers() {
        var link = new Object();
        var window = new Object();
        assertTrue(sameWindow(link, link, window, window, 7, 7, false));
        assertFalse(sameWindow(link, link, window, new Object(), 7, 7, false));
        assertFalse(sameWindow(link, new Object(), window, window, 7, 7, false));
        assertFalse(sameWindow(link, link, window, null, 7, 7, false));
        assertFalse(sameWindow(link, link, window, window, 7, 8, false));
        assertFalse(sameWindow(link, link, window, window, 7, 7, true));
    }

    @Test void commonWallNeedsEveryOwnerButIndependentPortsKeepTheirOwnOwner() {
        var left = furnace(0);
        var right = furnace(2);
        var members = List.of(left, right);
        assertTrue(verifiedOwners(members, FEED, Port.INPUT_BUS, member -> true));
        assertFalse(verifiedOwners(members, FEED, Port.INPUT_BUS, member -> member == left));
        assertFalse(verifiedOwners(members, DRAIN, Port.OUTPUT_HATCH, member -> member == right));
        assertFalse(verifiedOwners(members, DRAIN, Port.INPUT_HATCH, member -> true));
        assertFalse(verifiedOwners(members, FEED, Port.OUTPUT_BUS, member -> true));
        assertTrue(verifiedOwners(members, right.outputBuses.get(0), Port.OUTPUT_BUS, member -> member == right));
        assertTrue(verifiedOwners(members, left.inputHatches.get(0), Port.INPUT_HATCH, member -> member == left));
    }

    @Test void sortedAndConsumedStockIsSafeButNewOrExcessStockIsNot() {
        var dust = ItemKey.of("test:dust", 1);
        var other = ItemKey.of("test:dust", 2);
        var mould = ItemKey.of("test:mould");
        var loaded = Map.of(dust, 32, mould, 1);
        assertTrue(accountedFor(loaded, Map.of(mould, 1, dust, 16)));
        assertTrue(accountedFor(loaded, Map.of()));
        assertFalse(accountedFor(loaded, Map.of(dust, 33)));
        assertFalse(accountedFor(loaded, Map.of(other, 1)));
        assertFalse(accountedFor(Map.of(), Map.of(dust, 1)));
    }

    @Test void onlyPositiveBoundedTwoSidedDeltasCanSettle() {
        assertTrue(matched(64, 63, 63, false, 1));
        assertFalse(matched(64, 63, 0, false, 1));
        assertFalse(matched(64, 0, 64, true, 1));
        assertFalse(matched(64, 0, 0, true, 1));
        assertFalse(matched(64, 65, 65, true, 1));
        assertFalse(matched(64, 1, 2, true, 1));
        assertFalse(matched(64, -1, -1, false, 1));
    }

    @Test void onlyConfirmedTopOffCanUseMoreThanTheOriginalBusSpace() {
        assertTrue(matched(44, 50, 44, true, 5, 64));
        assertTrue(matched(44, 64, -20, true, 5, 64));
        assertFalse(matched(44, 50, 45, true, 5, 64));
        assertFalse(matched(44, 50, 44, true, 5, 0));
        assertFalse(matched(44, 50, 44, false, 5, 64));
        assertFalse(matched(44, 65, 44, true, 5, 64));
    }

    @Test void immediateConsumptionAndConcurrentOutputRequireWholeBatchesOnThisPort() {
        assertTrue(matched(20, 20, 0, true, 5));
        assertTrue(matched(20, 20, -5, true, 5));
        assertFalse(matched(20, 20, 1, true, 5));
        assertTrue(matched(1000, 1000, -11000, true, 3000));
        assertFalse(matched(1000, 1000, -11000, false, 3000));
        assertFalse(matched(1000, 1000, -11000, true, 0));
    }

    @Test void privateHatchesSettleBeforeActiveFlagButSharedOrReclaimedStocksNeedProof() {
        assertTrue(matchedFluid(1000, 1000, 1000, 0, true, false, false, 500));
        assertFalse(matchedFluid(1000, 1000, 1000, 100, true, false, false, 500));
        assertTrue(matchedFluid(1000, 1000, 1000, 0, true, true, false, 500));
        assertTrue(matchedFluid(1000, 1000, 1000, 0, true, true, true, 500));
        for (int delta : new int[]{-17, 6, 823, 1050}) {
            assertTrue(matchedFluid(1000, 1000, 1000, delta, true, true, false, 0));
            assertTrue(matchedFluid(1000, 1000, 1000, delta, true, false, true, 500));
            assertFalse(matchedFluid(1000, 1000, 0, delta, true, true, true, 0));
            assertFalse(matchedFluid(1000, 1001, 1001, delta, true, true, true, 0));
            assertTrue(matchedFluid(1000, 1000, 1000, delta, false, false, false, 500));
            assertTrue(matchedFluid(1000, 1000, 1000, delta, false, false, true, 0));
            assertFalse(matchedFluid(1000, 1000, 1000, delta, false, true, false, 500));
            assertFalse(matchedFluid(1000, 1000, 0, delta, false, false, true, 500));
            assertTrue(matchedFluid(900, 1000, 1000, delta, false, false, true, 500));
            assertFalse(matchedFluid(900, 1000, 1000, delta, false, true, true, 500));
        }
    }

    @Test void drainingRequiresMatchingContainersAndCannotCreditTankLossAlone() {
        var before = new MachineTransfer.Containers(4, 1, 1000, 1000);
        assertEquals(0, before.transferred(new MachineTransfer.Containers(2, 1, 1000, 1000),
                false, 0, 2, 1000, true));
        assertEquals(0, before.transferred(new MachineTransfer.Containers(4, 2, 2000, 2000),
                false, 0, 2, 1000, true));
        assertEquals(0, before.transferred(new MachineTransfer.Containers(2, 3, 3000, 3000),
                false, 0, 1, 1000, true));
        assertEquals(800, before.transferred(new MachineTransfer.Containers(3, 2, 1800, 1800),
                false, 0, 1, 1000, false));
        assertEquals(3000, before.transferred(new MachineTransfer.Containers(1, 4, 4000, 4000),
                false, 0, 4, 1000, true));
        assertEquals(0, MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeVerifiedOutputDrainMb(3000, 2000, 1000, 1000));
        assertEquals(0, MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeVerifiedOutputDrainMb(3000, 1000, 1000, 2000));
    }

    @Test void refillCannotTurnAPartialDrainIntoUsingReservedEmptyCells() {
        assertFalse(mayBatchDrain(true, 8, 2, 1000, 2000, 8000));
        assertFalse(mayBatchDrain(true, 8, 8, 1000, 8000, 2000));
        assertFalse(mayBatchDrain(true, 8, 8, 1000, 7500, 8000));
        assertTrue(mayBatchDrain(true, 8, 8, 1000, 8000, 8000));
        assertFalse(mayBatchDrain(true, 64, 64, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test void circuitChangeIsSentOnceAndMustBeObservedBeforeLoading() {
        assertEquals(Circuit.HOLD, circuit(7, -1, false, false, 0));
        assertEquals(Circuit.HOLD, circuit(25, 24, true, false, 0));
        assertEquals(Circuit.SEND, circuit(7, 5, true, false, 0));
        for (int tick = 0; tick < WAIT_TICKS; tick++)
            assertEquals(Circuit.WAIT, circuit(7, 5, true, true, tick));
        assertEquals(Circuit.HOLD, circuit(7, 5, true, true, WAIT_TICKS));
        assertEquals(Circuit.READY, circuit(7, 7, true, true, 15));
        assertEquals(Circuit.SEND, circuit(0, 7, true, false, 0));
        assertEquals(Circuit.READY, circuit(0, -1, false, false, 0));
    }
}
