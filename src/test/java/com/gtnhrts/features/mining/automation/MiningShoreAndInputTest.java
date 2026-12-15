package com.gtnhrts.features.mining.automation;

import com.gtnhrts.client.AutoInputGuard.ScreenLockPolicy;
import com.gtnhrts.world.BlockPos3;
import java.util.ArrayDeque;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MiningShoreAndInputTest {
    @Test
    void automationCameraSwitchControlsBothMouseAndViewDuringBreedingAndPathing() {
        assertFalse(ScreenLockPolicy.locksWorldLook(false, true, false, false));
        assertFalse(ScreenLockPolicy.allowsCameraTurn(false, false, false));
        assertTrue(ScreenLockPolicy.locksWorldLook(true, true, false, false));
        assertTrue(ScreenLockPolicy.allowsCameraTurn(true, false, false));
        assertFalse(ScreenLockPolicy.allowsCameraTurn(true, true, false));
        assertFalse(ScreenLockPolicy.allowsCameraTurn(true, false, true));
    }

    @Test
    void miningKeepsMouseLookEvenWhileNavigationOwnsMovement() {
        assertFalse(ScreenLockPolicy.locksWorldLook(true, true, true, false));
        assertFalse(ScreenLockPolicy.locksWorldLook(true, true, false, true));
        assertTrue(ScreenLockPolicy.locksWorldLook(true, true, false, false));
        assertFalse(ScreenLockPolicy.locksWorldLook(true, false, false, false));
    }

    @Test
    void swimsAroundAnObstructionToTheBankOnTheDestinationSide() {
        BlockPos3 start = new BlockPos3(0, 62, 0);
        BlockPos3 bank = start.offset(3, 0, 0);
        BlockPos3 wall = start.offset(1, 0, 0);
        ArrayDeque<BlockPos3> route = ShorePath.find(start, 20, 0, true, p -> {
            if (p.equals(bank) || p.equals(start.offset(-2, 0, 0))) return ShorePath.Cell.BANK;
            if (p.equals(wall) || Math.abs(p.z) > 1 || p.x < -2 || p.x > 3) return ShorePath.Cell.BLOCKED;
            return ShorePath.Cell.WATER;
        }, Collections.emptySet());
        assertEquals(bank, route.getLast());
        assertFalse(route.contains(wall));
        BlockPos3 previous = start;
        for (BlockPos3 p : route) {
            assertEquals(1, previous.manhattan(p));
            previous = p;
        }
    }

    @Test
    void openWaterMakesForwardProgressInsteadOfReturningToTheEntryBank() {
        BlockPos3 start = new BlockPos3(0, 62, 0);
        ArrayDeque<BlockPos3> route = ShorePath.find(start, 70, 0, true,
                p -> p.x == -1 ? ShorePath.Cell.BANK : ShorePath.Cell.WATER, Collections.emptySet());
        assertTrue(route.getLast().x > 0);
        assertEquals(start.offset(-1, 0, 0), ShorePath.find(start, 70, 0, false,
                p -> p.x == -1 ? ShorePath.Cell.BANK : ShorePath.Cell.WATER, Collections.emptySet()).getLast());
        assertTrue(ShorePath.find(start, 70, 0, true, p -> ShorePath.Cell.BLOCKED, Collections.emptySet()).isEmpty());
    }
}
