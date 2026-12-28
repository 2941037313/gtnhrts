package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.open.StorageOpenPolicy;
import com.gtnhrts.interaction.window.HeadlessContainerHelper.LatePopupPolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageOpenPolicyTest {
    @Test
    void delayedWindowIsAssociatedOnlyWithTheLongerStorageAttempt() {
        long start = 5000L, arrival = start + 4000L;
        assertFalse(LatePopupPolicy.shouldArmSuppression(start, arrival));
        long budget = LatePopupPolicy.storageBudgetMs(new StorageOpenPolicy(40, 3).timeout(1));
        assertTrue(LatePopupPolicy.isPending(start, arrival, budget));
        assertFalse(LatePopupPolicy.isPending(start, start + budget + 1, budget));
        assertFalse(LatePopupPolicy.isPending(0, arrival, budget));
        assertTrue(LatePopupPolicy.isPlayerOpen(true, true, true, true, false));
    }
    @Test
    void growsWaitForNetworkLatencyAndStopsAfterExactlyThreeRetries() {
        var policy = new StorageOpenPolicy(40, 3);
        for (int sent = 1; sent <= 4; ++sent) {
            assertEquals(40 * sent, policy.timeout(sent - 1));
            assertEquals(sent < 4, policy.retry(sent, false));
            assertFalse(policy.retry(sent, true));
        }
    }

    @Test
    void invalidConfigCannotEnableInfiniteRetriesOrInstantTimeouts() {
        var fast = new StorageOpenPolicy(-5, -1);
        assertEquals(10, fast.timeout(0));
        assertFalse(fast.retry(1, false));
        var slow = new StorageOpenPolicy(Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertEquals(200, slow.timeout(0));
        assertEquals(200, slow.timeout(5));
        assertFalse(slow.retry(6, false));
    }
}
