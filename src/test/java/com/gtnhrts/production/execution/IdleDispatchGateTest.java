package com.gtnhrts.production.execution;

import com.gtnhrts.production.lines.AdaptiveHarvestTracker;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class IdleDispatchGateTest {
    private final IdleDispatchGate gate = new IdleDispatchGate();

    private IdleDispatchGate.State state(int change) {
        var pos = new BlockPos3(change == 4 ? 1 : 0, 60, 0);
        var run = new IdleDispatchGate.Machine(1, change == 10 ? 0 : 1, change == 11 ? 2 : 0,
                change == 12 ? 2 : 0, change == 13, change == 14, change == 15, change == 16);
        return new IdleDispatchGate.State(change == 1 ? 1 : 0, change == 2 ? 1 : 0, change == 3 ? 1 : 0,
                pos, change == 5 ? pos : null, change == 6, change == 7, change == 8 ? 1 : 0, 0, change == 9,
                List.of(run), List.of(new IdleDispatchGate.Melt(2, true, 1, change == 17 ? 1 : 0)));
    }

    @Test void wakeAtFirstDeadlineWhileIdleTimersAdvanceEveryTick() {
        for (int delay : new int[]{0, 1, 5, 10, 80}) {
            gate.waitUntil(50, 50 + delay, state(0));
            int tick = 51;
            while (gate.sleep(tick, state(0), false)) tick++;
            assertEquals(50 + Math.max(1, Math.min(delay, 10)), tick);
        }
    }

    @Test void inspectingAndDispatchingALineAdvanceItsHarvestClockOnlyOnce() {
        var tracker = new AdaptiveHarvestTracker(AdaptiveHarvestTracker.Tier.CLIENT_SYNCED_DIRECT, 80);
        for (int tick = 1; tick <= 5; tick++) {
            assertFalse(tracker.tickAndShouldProbe(tick));
            assertFalse(tracker.tickAndShouldProbe(tick));
        }
        assertTrue(tracker.tickAndShouldProbe(6));
        assertTrue(tracker.tickAndShouldProbe(6));
        tracker.recordEmptyProbe();
        assertFalse(tracker.tickAndShouldProbe(6));
        assertEquals(5, tracker.getTicksUntilNextProbe());
        assertEquals(6, tracker.getTotalElapsedTicks());
    }

    @Test void eachObservedChangeOrAnEmergencyWakesImmediatelyAndDisarms() {
        for (int i = 0; i <= 17; i++) {
            gate.waitUntil(20, 30, state(0));
            assertTrue(gate.sleep(21, state(0), false));
            assertFalse(gate.sleep(22, state(i), i == 0));
            assertFalse(gate.sleep(23, state(0), false));
        }
    }
}
