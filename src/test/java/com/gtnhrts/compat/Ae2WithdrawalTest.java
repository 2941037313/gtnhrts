package com.gtnhrts.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Ae2WithdrawalTest {
    @Test void takesTheNearestLargerStackOnlyWhenReturningTheTailCostsLess() {
        assertEquals(new Ae2Withdrawal.Batch("SPLIT_OR_PLACE_SINGLE", 1, 32, true),
                Ae2Withdrawal.rounded(31, 64, 4096, 64, 2));
        assertEquals(new Ae2Withdrawal.Batch("PICKUP_OR_SET_DOWN", 1, 64, true),
                Ae2Withdrawal.rounded(63, 64, 4096, 64, 2));
        assertNull(Ae2Withdrawal.rounded(4, 64, 4096, 64, 12));
        assertNull(Ae2Withdrawal.rounded(23, 64, 4096, 64, 5));
        assertNull(Ae2Withdrawal.rounded(33, 64, 4096, 64, 50));
    }

    @Test void usesHalfAStackOrOneBoundedCursorBatchForTheTail() {
        assertEquals(new Ae2Withdrawal.Batch("SPLIT_OR_PLACE_SINGLE", 1, 32, true),
                Ae2Withdrawal.plan(false, 32, 64, 1500, 64, 32, true));
        assertEquals(new Ae2Withdrawal.Batch("PICKUP_SINGLE", 16, 16, true),
                Ae2Withdrawal.plan(false, 31, 64, 1500, 64, 32, true));
        assertEquals(new Ae2Withdrawal.Batch("SHIFT_CLICK", 1, 16, false),
                Ae2Withdrawal.plan(true, 16, 16, 300, 0, 32, true));
        assertEquals(8, Ae2Withdrawal.plan(false, 12, 16, 400, 64, 16, true).maxItems());
        assertEquals(1, Ae2Withdrawal.plan(false, 32, 64, 100, 64, 16, false).maxItems());
        assertNull(Ae2Withdrawal.plan(false, 10, 64, 100, 0, 16, true));
        assertNull(Ae2Withdrawal.plan(false, 10, 64, 100, 64, 0, true));
        assertNull(Ae2Withdrawal.plan(true, 64, 64, 0, 64, 1, true));
    }

    @Test void changingStockCannotTurnAnExactRequestIntoAnOverdraw() {
        for (int size : new int[]{1, 16, 63, 64}) {
            for (int need = 1; need <= size; need++) {
                for (int room : new int[]{1, 8, 31, 32, 64}) {
                    for (int stock : new int[]{1, 9, 31, 88, Integer.MAX_VALUE}) {
                        for (int budget : new int[]{1, 6, 256}) {
                            var batch = Ae2Withdrawal.plan(false, need, size, stock, room, budget, true);
                            assertTrue(batch.maxItems() > 0 && batch.maxItems() <= Math.min(room, need));
                            assertTrue(batch.packets() <= Math.min(budget, Ae2Withdrawal.MAX_BURST));
                            if (batch.action().equals("SPLIT_OR_PLACE_SINGLE")) {
                                assertEquals((size + 1) / 2, batch.maxItems());
                                assertEquals(1, batch.packets());
                            } else {
                                assertEquals("PICKUP_SINGLE", batch.action());
                                assertEquals(batch.packets(), batch.maxItems());
                                assertTrue(batch.maxItems() <= stock);
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void neverFallsBackToAnUnboundedPickupForSingleItems() {
        assertEquals("PICKUP_SINGLE", Ae2Withdrawal.action(false));
        assertEquals("SHIFT_CLICK", Ae2Withdrawal.action(true));
    }

    @Test
    void fullStackUsesRealCapacityAndCannotOverflow() {
        assertFalse(Ae2Withdrawal.canTakeStack(16, 64, 1));
        assertTrue(Ae2Withdrawal.canTakeStack(16, 16, 1));
        assertFalse(Ae2Withdrawal.canTakeStack(16000, 64, 1000));
        assertTrue(Ae2Withdrawal.canTakeStack(16000, 64, 250));
        assertFalse(Ae2Withdrawal.canTakeStack(64000, 64, 0));
        assertFalse(Ae2Withdrawal.canTakeStack(Integer.MAX_VALUE, 64, Integer.MAX_VALUE));
    }
}
