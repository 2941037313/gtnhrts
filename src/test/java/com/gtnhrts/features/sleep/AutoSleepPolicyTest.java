package com.gtnhrts.features.sleep;

import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static com.gtnhrts.features.sleep.AutoSleepController.Policy.*;
import static org.junit.jupiter.api.Assertions.*;

class AutoSleepPolicyTest {
    @Test
    void detectsNightAndThunderstormSleepWindows() {
        assertFalse(isSleepWindow(6000L, true, false));
        assertTrue(isSleepWindow(13000L, true, false));
        assertTrue(isSleepWindow(18000L, false, false));
        assertTrue(isSleepWindow(6000L, true, true));
        assertTrue(isSleepWindow(24000L + 12600L, true, false));
        assertFalse(isSleepWindow(24000L + 1000L, true, false));
    }

    @Test
    void blocksSleepInUnsafeDimensionsOrDuringActiveControl() {
        assertTrue(canStartAutoSleep(true, true, false, false, false, false, false, false, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(false, true, false, false, false, false, false, false, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, false, false, false, false, false, false, false, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, true, true, false, false, false, false, false, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, true, false, true, false, false, false, false, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, true, false, false, false, false, true, false, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, true, false, false, false, false, false, true, false, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, true, false, false, false, false, false, false, true, 13500L, false, false));
        assertFalse(canStartAutoSleep(true, true, false, false, false, false, false, false, false, 6000L, true, false));
    }

    @Test
    void enforcesVanillaBedClickRangeAndDeduplicatesBedHalves() {
        BlockPos3 bed = new BlockPos3(10, 64, 20);
        assertTrue(isWithinSleepClickRange(10.5, 64.0, 22.0, bed));
        assertTrue(isWithinSleepClickRange(10.5, 65.0, 21.5, bed));
        assertTrue(isWithinSleepClickRange(10.5, 64.5, 21.5, bed));
        assertFalse(isWithinSleepClickRange(14.0, 64.0, 20.5, bed));
        assertFalse(isWithinSleepClickRange(10.5, 66.5, 20.5, bed));
        // 服务端检查床头整数坐标，距方块中心 2.6 格仍可能已超过 3 格。
        assertFalse(isWithinSleepClickRange(13.1, 64.0, 20.5, bed));
        assertFalse(isWithinSleepClickRange(10.5, 64.0, 23.1, bed));

        assertTrue(isAdjacentBedHalf(bed, new BlockPos3(11, 64, 20)));
        assertFalse(isAdjacentBedHalf(bed, new BlockPos3(11, 64, 21)));
        assertFalse(isAdjacentBedHalf(bed, new BlockPos3(10, 65, 20)));
    }

    @Test
    void blockedArrivalUsesOnlyVisibleUntriedStandsInsideSleepRange() {
        BlockPos3 bed = new BlockPos3(681, 4, 405);
        BlockPos3 blocked = bed.offset(0, 0, 2); // 超级缸在床头与首次抵达点之间
        BlockPos3 side = bed.offset(1, 0, 1);
        BlockPos3 tooFar = bed.offset(0, 0, 3);
        BlockPos3 tooHigh = bed.offset(1, 2, 0);
        BlockPos3 slab = bed.offset(0, 2, 1);
        assertEquals(Set.of(side, slab), sleepStands(bed, List.of(blocked, side, tooFar, tooHigh, slab),
                Set.of(blocked), pos -> pos.equals(slab) ? pos.y - 0.5 : pos.y));
        assertTrue(sleepStands(bed, List.of(), Set.of(blocked), pos -> pos.y).isEmpty());
        assertTrue(sleepStands(bed, List.of(blocked, tooFar, tooHigh), Set.of(blocked), pos -> pos.y).isEmpty());
    }

    @Test
    void allowsTwoDistinctRepositionsWithoutInterruptingOngoingNavigation() {
        BlockPos3 first = new BlockPos3(681, 4, 407);
        BlockPos3 second = first.offset(1, 0, 0);
        BlockPos3 third = first.offset(-1, 0, 0);
        assertTrue(canRetryStand(NavigationEngine.State.ARRIVED, Set.of(), first));
        assertTrue(canRetryStand(NavigationEngine.State.IDLE, Set.of(first), second));
        assertFalse(canRetryStand(NavigationEngine.State.ARRIVED, Set.of(first), first));
        assertFalse(canRetryStand(NavigationEngine.State.ARRIVED, Set.of(first, second), third));
        assertFalse(canRetryStand(NavigationEngine.State.CALCULATING, Set.of(), first));
        assertFalse(canRetryStand(NavigationEngine.State.PATHING, Set.of(), first));
        assertFalse(canRetryStand(NavigationEngine.State.FAILED, Set.of(), first));
    }

    @Test
    void selectsNearestNonCooldownBedOnSameFloorFirst() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 nearCooled = new BlockPos3(3, 64, 0);
        BlockPos3 sameFloor = new BlockPos3(8, 64, 0);
        BlockPos3 upperFloor = new BlockPos3(5, 70, 0);

        BlockPos3 picked = selectNearestBed(feet, Arrays.asList(nearCooled, upperFloor, sameFloor), Set.of(nearCooled));
        assertEquals(sameFloor, picked);
        assertNull(selectNearestBed(feet, Collections.singletonList(nearCooled), Set.of(nearCooled)));
    }
}
