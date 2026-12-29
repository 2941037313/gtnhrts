package com.gtnhrts.api.ui;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.api.ui.QueuePreviewState.*;
import static org.junit.jupiter.api.Assertions.*;

class QueuePreviewStateTest {
    @Test
    void automaticInventoryRefreshKeepsTheDisplayedTree() {
        assertFalse(IDLE.showLoading(true));
        assertFalse(REFRESHING.showLoading(true));
        assertTrue(REFRESHING.showLoading(false));
        assertTrue(REQUESTED.showLoading(false));
        assertTrue(REQUESTED.showLoading(true));
    }

    @Test
    void changingStockCannotTurnABackgroundCheckIntoARescanLoop() {
        assertFalse(REFRESHING.retryImmediately(false, true));
        assertTrue(REQUESTED.retryImmediately(false, true));
        assertFalse(REQUESTED.retryImmediately(true, true));
        assertFalse(REQUESTED.retryImmediately(false, false));
    }

    @Test
    void aContinuouslyChangingBaseDelaysTheNextCheckWithoutRepeatedImmediateRetries() {
        assertEquals(400_000_000L, QueuePreviewState.refreshDelay(false));
        assertEquals(2_000_000_000L, QueuePreviewState.refreshDelay(true));
        assertFalse(REFRESHING.retryImmediately(false, true));
    }
}
