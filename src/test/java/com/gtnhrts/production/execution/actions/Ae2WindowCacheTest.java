package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Ae2WindowCacheTest {
    @Test void aPartialPageOrPendingUpdateMustNotEraseThePreviousMeListing() {
        for (var status : com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status.values()) {
            assertFalse(Ae2WindowCache.disconnected(status, false), "Power can arrive after the first packet");
            assertEquals(status == com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status.UNPOWERED,
                    Ae2WindowCache.disconnected(status, true));
        }
    }

    @Test void stableButOldListingCannotBePublishedAfterAWithdrawalOrDeposit() {
        assertFalse(Ae2WindowCache.canPublish(0, 0));
        assertTrue(Ae2WindowCache.canPublish(0, 100));
        assertFalse(Ae2WindowCache.canPublish(100, 100));
        assertFalse(Ae2WindowCache.canPublish(100, 99));
        assertTrue(Ae2WindowCache.canPublish(100, 101));
    }
}
