package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryRoundsTest {
    private final BlockPos3 furnace = new BlockPos3(1, 1, 1);
    private final BlockPos3 tank = furnace.offset(0, 1, 0);

    @Test void longBatchNeverBlocksReadyMachineAndDoesNotRequireManualResume() {
        var rounds = new RecoveryRounds();
        rounds.busy(furnace, 0);
        rounds.busy(tank, 1);
        assertNull(rounds.next(19, p -> fail("do not reopen the same window immediately")));
        assertEquals(tank, rounds.next(22, furnace::equals));
        for (int tick = 23; tick < 12000; tick++)
            assertNull(rounds.next(tick, furnace::equals));
        assertTrue(rounds.waiting());
        assertEquals(furnace, rounds.next(12020, p -> false));
        assertTrue(rounds.empty());
    }

    @Test void newBlockedOutputWakesOnlyTheCheckedOutletWhileItsControllerIsStillLit() {
        var rounds = new RecoveryRounds();
        rounds.busy(furnace, 0);
        rounds.busy(tank, 0);
        rounds.checkedOutput(tank, 500);
        assertNull(rounds.next(20, p -> !rounds.newOutput(p, 500)));
        assertEquals(tank, rounds.next(30, p -> !rounds.newOutput(p, 750)));
        assertFalse(rounds.newOutput(tank, 750));
        assertTrue(rounds.waiting());
        assertEquals(furnace, rounds.next(40, p -> false));
        assertTrue(rounds.empty());
    }

    @Test void residualFluidRetriesAfterOtherTargetsAndStillMissingIsReportedOnce() {
        var rounds = new RecoveryRounds();
        rounds.missing(tank, "660 L", true);
        rounds.busy(furnace, 10);
        assertNull(rounds.next(30, p -> true));
        assertEquals(furnace, rounds.next(50, p -> false));
        assertEquals(tank, rounds.next(51, p -> false));
        assertTrue(rounds.empty());
        rounds.missing(tank, "396 L", true);
        assertNull(rounds.next(60, p -> false));
        assertFalse(rounds.waiting());
        assertEquals("396 L", rounds.reason());
    }
}
