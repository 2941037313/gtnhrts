package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Ae2WindowCacheTest {
    @Test void stableButOldListingCannotBePublishedAfterAWithdrawalOrDeposit() {
        assertFalse(Ae2WindowCache.canPublish(0, 0));
        assertTrue(Ae2WindowCache.canPublish(0, 100));
        assertFalse(Ae2WindowCache.canPublish(100, 100));
        assertFalse(Ae2WindowCache.canPublish(100, 99));
        assertTrue(Ae2WindowCache.canPublish(100, 101));
    }
}
