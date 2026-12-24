package com.gtnhrts.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Ae2WithdrawalTest {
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
