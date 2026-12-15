package com.gtnhrts.navigation.pathing;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WalkProgressTest {
    @Test
    void requiresSustainedCollisionOnTheSameWalkingStepWithoutProgress() {
        WalkProgress walk = new WalkProgress();
        for (int tick = 1; tick <= 30; tick++) {
            assertFalse(walk.observe(0, tick, 1.5 - 0.02 * tick, true));
        }
        // 跳过开门或挖掘的 tick，随后又切换到下一步。
        for (int tick = 40; tick < 60; tick++) assertFalse(walk.observe(0, tick, 0.9, true));
        for (int tick = 60; tick < 84; tick++) assertFalse(walk.observe(1, tick, 0.9, true));
        assertTrue(walk.observe(1, 84, 0.9, true));
        assertFalse(walk.observe(1, 85, 0.9, false));
    }
}
