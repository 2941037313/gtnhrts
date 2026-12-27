package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BulkStorageReturnTest {
    @Test void pickAStackAndReturnTheOddRemainderOnlyWhenItSavesClicks() {
        assertTrue(BulkStorageReturn.faster(29, 64, 64, 64));
        assertTrue(BulkStorageReturn.faster(61, 64, 64, 64));
        assertTrue(BulkStorageReturn.faster(14, 16, 16, 16));
        assertFalse(BulkStorageReturn.faster(3, 64, 64, 64));
        assertFalse(BulkStorageReturn.faster(22, 64, 64, 31));
        assertFalse(BulkStorageReturn.faster(32, 32, 64, 64));
    }
}
