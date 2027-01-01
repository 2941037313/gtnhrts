package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.open.ApproachCandidates;
import com.gtnhrts.production.execution.actions.StorageFetchAction.DrawerReachPolicy;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.IntStream;

import static com.gtnhrts.production.execution.actions.StorageFetchAction.DrawerReceipt.*;
import static org.junit.jupiter.api.Assertions.*;

class StorageRouteScenarioTest {
    @Test void runningOutOfCellsDoesNotBlacklistTheChlorineTankForTheNextTrip() {
        var chlorine = ItemKey.fluid("chlorine");
        var missingItem = ItemKey.of("test:dust");
        var remaining = Map.of(chlorine, 2000, missingItem, 1);
        assertEquals(Set.of(missingItem), StorageFetchAction.ZeroProgressExhaustionPolicy
                .collectStorageExhaustedKeys(remaining, false, false, false, chlorine));
        assertEquals(Set.of(chlorine, missingItem), StorageFetchAction.ZeroProgressExhaustionPolicy
                .collectStorageExhaustedKeys(remaining, false, false, false, null));
    }

    @Test void anUnreachableDrawerIsSkippedWithoutMarkingItsContentsEmpty() {
        var drawer = new BlockPos3(0,87,0);
        var second = drawer.offset(4,-1,0);
        var log = ItemKey.of("minecraft:log",0);
        var other = ItemKey.of("minecraft:planks",0);
        var fetch = new StorageFetchAction(drawer,Map.of(log,2));
        assertEquals(IExecutionStep.Status.FAILED,fetch.unavailable("未取到原木"));
        assertTrue(fetch.canTryOtherStorage());
        assertTrue(fetch.getStorageExhaustedKeys().isEmpty());
        assertEquals(Set.of(log), fetch.deferredKeys());
        assertEquals(StorageFetchAction.VisitOutcome.DEFERRED, fetch.visitOutcome());
        assertTrue(fetch.visitDetail(fetch.visitOutcome()).contains("未取到原木"));
        var raw = Map.of(drawer,Map.of(log,64,other,8),second,Map.of(log,2));
        var after = ProductionJob.FluidContainerReservationPolicy.buildUnreservedPerStorageSnapshots(
                raw,Map.of(),Map.of(log,Set.of(drawer)));
        assertEquals(Map.of(other,8),after.get(drawer));
        assertEquals(2,after.get(second).get(log));
        assertEquals(64,raw.get(drawer).get(log));
    }

    @Test void secondAttemptMustReachFrontInsteadOfCancellingTheWalk() {
        var front = new BlockPos3(0,86,0);
        var near = front.offset(1,0,0);
        assertTrue(StorageFetchAction.reachedDrawerFront(false,false,near,front));
        assertFalse(StorageFetchAction.reachedDrawerFront(true,false,near,front));
        assertTrue(StorageFetchAction.reachedDrawerFront(true,false,front,front));
        assertTrue(StorageFetchAction.reachedDrawerFront(true,true,near,front));
    }

    @Test void delayedInventoryAfterDrawerDecrementMustNotRepeatClick() {
        var log = ItemKey.of("minecraft:log", 0);
        var delayed = new StorageFetchAction.DrawerWithdrawal(log, 3, 0, 64);
        assertEquals(WAIT, delayed.check(3, 0, 63));
        // 第 2 tick 管道已补回原木，第 20 tick 玩家才收到。
        for (int tick = 2; tick < 20; tick++) assertEquals(WAIT, delayed.check(3, 0, 64));
        assertEquals(RECEIVED, delayed.check(4, 0, 64));
    }

    @Test void approachWithoutRepeatingAnUnconfirmedDrawerClick() {
        var log = ItemKey.of("minecraft:log", 0);
        var unchanged = new StorageFetchAction.DrawerWithdrawal(log, 0, 1, 64);
        for (int tick = 1; tick < 16; tick++) assertEquals(WAIT, unchanged.check(0, 1, 64));
        assertEquals(APPROACH, unchanged.check(0, 1, 64));
        for (int tick = 17; tick < 40; tick++) assertEquals(WAIT, unchanged.check(0, 1, 64));
        assertEquals(UNCERTAIN, unchanged.check(0, 1, 64));
        var disappeared = new StorageFetchAction.DrawerWithdrawal(log, 0, 1, 1);
        for (int tick = 1; tick < 40; tick++) assertEquals(WAIT, disappeared.check(0, -1, 0));
        assertEquals(UNCERTAIN, disappeared.check(0, -1, 0));
    }

    @Test void recoveryCreditsOnlyAnEqualSourceDecreaseAndBackpackIncrease() {
        assertEquals(0, MachineRecoveryHarvestAction.received(16, 0, 4, 4));
        assertEquals(0, MachineRecoveryHarvestAction.received(16, 16, 4, 20));
        assertEquals(0, MachineRecoveryHarvestAction.received(16, 8, 4, 20));
        assertEquals(8, MachineRecoveryHarvestAction.received(16, 8, 4, 12));
        assertEquals(16, MachineRecoveryHarvestAction.received(16, 0, 4, 20));
    }

    @Test void digitalTankSurfaceUsesTheActualFilledCellAndNeverRoundsDirectOrdersUp() {
        assertEquals(22, GtTankClick.cells(64, 64, 1000, 21900, 256000, false));
        assertEquals(21, GtTankClick.cells(64, 64, 1000, 21900, 256000, true));
        assertEquals(5, GtTankClick.cells(64, 64, 144, 720, 544824, true));
        assertEquals(1, GtTankClick.cells(1, 1, 64000, 64000, 256000, false));
        assertEquals(0, GtTankClick.cells(1, 1, 64000, 350, 256000, true));
        assertEquals(3, GtTankClick.cells(64, 3, 1000, 5000, 256000, false));
        for (int filled = 1; filled < 22; filled++)
            assertTrue(StorageFetchAction.waitForTankBatch(22 - filled, filled, 22, 64, 0));
        assertFalse(StorageFetchAction.waitForTankBatch(0, 22, 22, 64, 0));
        assertFalse(StorageFetchAction.waitForTankBatch(15, 1, 16, 1, 0));
        assertFalse(StorageFetchAction.waitForTankBatch(4, 18, 22, 64, 12));
    }

    @Test void tankPickupNeedsExactDeliveryAndMustNotPullExtraCells() {
        assertFalse(StorageFetchAction.fitsTankRequest(16, 1000, 1000));
        assertTrue(StorageFetchAction.fitsTankRequest(1, 1000, 1000));
        assertTrue(StorageFetchAction.fitsTankRequest(2, 1000, 1500));
        var transfer = new StorageFetchAction.TankPickup(ItemKey.fluid("water"), 5000, 2000, 2);
        assertFalse(transfer.matches(5000));
        assertFalse(transfer.matches(6000));
        assertFalse(transfer.matches(8000));
        assertTrue(transfer.matches(7000));
    }

    @Test void blockedFirstChoiceKeepsOtherPrimaryAndLaterFloorCandidates() {
        var all = IntStream.range(0,50).mapToObj(i -> new BlockPos3(i % 10,86+i/10,0)).toList();
        var candidates = new ApproachCandidates(all,all.subList(0,8));
        assertEquals(8,candidates.current().size());
        var next = candidates.advance(all.get(0),false);
        assertFalse(next.contains(all.get(0)));
        assertTrue(next.contains(all.get(1)));
        assertTrue(next.contains(all.get(12)));
        Set<BlockPos3> seen = new HashSet<>();
        seen.add(all.get(0));
        for (int i=0;i<5 && !next.isEmpty();i++) {
            for (var p : next) assertTrue(seen.add(p));
            next = candidates.advance(all.get(0),true);
        }
        assertEquals(new HashSet<>(all),seen);
        assertTrue(next.isEmpty());
    }

    @Test void earlyClickOutsidePrimaryGroupKeepsAllPreferredStops() {
        var click = new BlockPos3(10,86,12);
        var preferred = List.of(click.offset(0,1,0), click.offset(1,1,0));
        var backup = click.offset(0,-1,0);
        var candidates = new ApproachCandidates(List.of(click,preferred.get(0),preferred.get(1),backup),preferred);
        // 提前右键失败，原先的首选站位尚未试过。后续整组无路也不能误删脚下的备用站位。
        assertEquals(preferred,candidates.advance(click,false));
        assertEquals(List.of(backup),candidates.advance(backup,true));
    }

    @Test void stalledRouteDropsOnlyItsEndpointEvenAfterPlayerSlidesAway() {
        var endpoint = new BlockPos3(4,103,8);
        var alternate = endpoint.offset(-1,0,0);
        var player = endpoint.offset(0,-2,0);
        var primary = List.of(endpoint,alternate);
        var candidates = new ApproachCandidates(primary,primary);
        assertEquals(primary,candidates.advance(player,false));
        assertEquals(List.of(alternate),candidates.advance(endpoint,false));
        assertTrue(candidates.advance(null,true).isEmpty());
    }

    @Test void highDiagonalMustWalkBeforeTryingTheNorthFace() {
        var front = new BlockPos3(8, 65, 83);
        assertFalse(StorageFetchAction.reachedDrawerFront(false, false, new BlockPos3(7, 66, 83), front));
        assertTrue(StorageFetchAction.reachedDrawerFront(true, false, front, front));
        assertFalse(DrawerReachPolicy.isWithinDrawerPickupReach(
                8.5, 65, 84.7, 8, 65, 84, 0, -1, 65, true));
    }

    @Test void repositionKeepsReceiptAliveWithoutReplayingTheClick() {
        var pending = new StorageFetchAction.DrawerWithdrawal(ItemKey.of("minecraft:sand"), 0, 0, 120);
        for (int i = 1; i < 16; i++) assertEquals(WAIT, pending.check(0, 0, 120));
        assertEquals(APPROACH, pending.check(0, 0, 120));
        pending.approachingFront();
        for (int i = 17; i <= 50; i++) assertEquals(WAIT, pending.check(0, 0, 120));
        assertEquals(RECEIVED, pending.check(64, 0, 56));
    }

    @Test void aLocalMissRetriesOnceFromTheFrontButNeverClicksAnObstruction() {
        assertEquals(DrawerReachPolicy.Aim.WALK_TO_FRONT, DrawerReachPolicy.aim(false, false));
        assertEquals(DrawerReachPolicy.Aim.CLICK, DrawerReachPolicy.aim(true, true));
        assertEquals(DrawerReachPolicy.Aim.BLOCKED, DrawerReachPolicy.aim(false, true));
    }
}
