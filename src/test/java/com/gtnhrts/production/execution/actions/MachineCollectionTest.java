package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.MachineProcessAction.DrainBatch;
import com.gtnhrts.production.execution.actions.MachineProcessAction.WindowRecovery;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MachineCollectionTest {
    @Test
    void electrolyzerCanRecoverAfterBothLoadingAndCollecting() {
        WindowRecovery window = new WindowRecovery();
        assertTrue(window.tryReopen());
        window.onProgress(); // 已投入 16 个空单元和 16000 mB 水
        assertTrue(window.tryReopen());
        window.onProgress(); // 已分批收到了氢气
        assertTrue(window.tryReopen());
    }

    @Test
    void stableDistilleryWindowResetsOnlyConsecutiveFailures() {
        WindowRecovery window = new WindowRecovery();
        for (int i = 0; i < WindowRecovery.MAX_PER_VISIT; i++) {
            assertTrue(window.tryReopen());
            for (int tick = 0; tick < WindowRecovery.STABLE_TICKS; tick++) window.onSyncedTick();
        }
        window.onProgress();
        assertFalse(window.tryReopen());
    }

    @Test
    void repeatedlyLosingTheSameWindowStopsAfterTwoRetries() {
        WindowRecovery window = new WindowRecovery();
        assertTrue(window.tryReopen());
        window.onSyncedTick();
        assertTrue(window.tryReopen());
        window.onSyncedTick();
        assertFalse(window.tryReopen());
    }

    @Test
    void smallSpaceOrReservedCellsLimitTheActualClicks() {
        assertEquals(new DrainBatch(false, 0), DrainBatch.plan(32000, 1000, 32000, 64, 0, true));
        assertEquals(new DrainBatch(false, 1), DrainBatch.plan(32000, 1000, 32000, 64, 1, true));
        assertEquals(new DrainBatch(false, 3), DrainBatch.plan(32000, 1000, 32000, 64, 3, true));
        assertEquals(new DrainBatch(true, 1), DrainBatch.plan(32000, 1000, 32000, 64, 32, true));
        assertEquals(new DrainBatch(false, 16), DrainBatch.plan(32000, 1000, 32000, 64, 32, false));
    }

    @Test
    void partialUniversalCellsAreFilledSeparatelyAndFixedCellsRespectRegisteredVolume() {
        assertEquals(new DrainBatch(false, 3), DrainBatch.plan(3200, 1000, 3200, 64, 32, true));
        assertEquals(new DrainBatch(false, 1), DrainBatch.plan(200, 200, 200, 61, 1, true));
        assertEquals(new DrainBatch(true, 1), DrainBatch.plan(432, 144, 432, 64, 3, true));
        assertEquals(new DrainBatch(false, 2), DrainBatch.plan(432, 144, 288, 64, 3, true));
        assertEquals(new DrainBatch(false, 0), DrainBatch.plan(432, 144, 0, 64, 3, true));
    }
}
