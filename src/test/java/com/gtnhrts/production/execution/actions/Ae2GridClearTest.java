package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import java.util.function.BooleanSupplier;

import static com.gtnhrts.production.execution.actions.Ae2GridClear.Step.*;
import static org.junit.jupiter.api.Assertions.*;

class Ae2GridClearTest {
    private final Ae2GridClear clear = new Ae2GridClear();
    private final BooleanSupplier noPacket = () -> fail("Unexpected MOVE_REGION");

    @Test void waitsForTheWholeGridButContinuesImmediatelyWhenEmpty() {
        assertEquals(WAIT, clear.advance(0, 0, 9, () -> true));
        assertTrue(clear.pending());
        assertEquals(WAIT, clear.advance(0, 0, 4, noPacket));
        assertEquals(READY, clear.advance(0, 0, 0, noPacket));
        assertTrue(clear.movedToMe());
        assertFalse(clear.pending());
    }

    @Test void partialAndFullRejectionTimeOutOnceAndNeverRetryForAnotherCell() {
        for (int remaining : new int[]{3, 9}) {
            var attempt = new Ae2GridClear();
            assertEquals(WAIT, attempt.advance(0, 0, 9, () -> true));
            for (int tick = 1; tick < 20; tick++)
                assertEquals(WAIT, attempt.advance(0, 0, remaining, noPacket));
            assertEquals(RECLAIM, attempt.advance(0, 0, remaining, noPacket));
            assertFalse(attempt.pending());
            assertEquals(RECLAIM, attempt.advance(0, 0, 1, noPacket));
            assertEquals(READY, attempt.advance(0, 0, 0, noPacket));
            assertEquals(remaining < 9, attempt.movedToMe());
        }
    }

    @Test void unavailablePacketFallsBackWithoutWaiting() {
        assertEquals(RECLAIM, clear.advance(0, 0, 2, () -> false));
        assertEquals(RECLAIM, clear.advance(0, 0, 1, noPacket));
        assertFalse(clear.pending());
        assertFalse(clear.movedToMe());
    }

    @Test void emptyAndInFlightGridsNeverSend() {
        assertEquals(READY, clear.advance(0, 0, 0, noPacket));
        assertEquals(HOLD, clear.advance(0, 1, 1, noPacket));
        assertEquals(HOLD, clear.advance(1, 0, 1, noPacket));
        assertEquals(READY, clear.advance(1, 0, 0, noPacket));
    }
}
