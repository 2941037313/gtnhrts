package com.gtnhrts.baritone.pathing;

import com.gtnhrts.baritone.api.BlockPos3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StairMovementTest {
    @Test
    void jumpWaitsForSidewaysDriftAndLowCeilingAlignment() {
        assertFalse(StairMovement.canStartJump(-0.11, true, 1, 0));
        assertFalse(StairMovement.canStartJump(0, false, 1.21, 0));
        assertFalse(StairMovement.canStartJump(0, false, 1.1, 0.21));
        assertTrue(StairMovement.canStartJump(0.1, false, 1.2, 0.2));
        assertTrue(StairMovement.canStartJump(0, true, 1.21, 0.21));
    }

    @Test
    void landingAllowsOneForwardCellAtTheTargetHeight() {
        BlockPos3 target = new BlockPos3(3, 64, 5);
        assertTrue(StairMovement.atLanding(target, target, 0, -1));
        assertTrue(StairMovement.atLanding(new BlockPos3(3, 64, 4), target, 0, -1));
        assertFalse(StairMovement.atLanding(new BlockPos3(3, 65, 4), target, 0, -1));
        assertFalse(StairMovement.atLanding(new BlockPos3(4, 64, 5), target, 0, -1));
        assertFalse(StairMovement.atLanding(new BlockPos3(3, 64, 3), target, 0, -1));
    }
}
