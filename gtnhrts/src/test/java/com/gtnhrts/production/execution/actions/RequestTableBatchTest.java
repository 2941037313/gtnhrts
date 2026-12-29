package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RequestTableBatchTest {
    @Test
    void partialDeliveryKeepsOriginalOrderOpen() {
        RequestTableBatch batch = new RequestTableBatch();
        assertEquals(64, batch.start(70, 128, 64));
        for (int i = 0; i < 19; i++) assertFalse(batch.ready(40));
        assertTrue(batch.ready(40));
        assertTrue(batch.credit(40, 40, 70));
        assertThrows(IllegalStateException.class, () -> batch.start(30, 88, 64));
        assertTrue(batch.credit(24, 24, 30));
        assertFalse(batch.pending());
        assertEquals(6, batch.start(6, 64, 64));
    }

    @Test
    void mergedDeliveryRestartsSettling() {
        RequestTableBatch batch = new RequestTableBatch();
        batch.start(64, 64, 64);
        for (int i = 0; i < 12; i++) assertFalse(batch.ready(8));
        for (int i = 0; i < 3; i++) assertFalse(batch.ready(64));
        assertTrue(batch.ready(64));
    }

    @Test
    void respectsCapacityAndRejectsUnconfirmedTransfers() {
        RequestTableBatch batch = new RequestTableBatch();
        assertEquals(3, batch.start(64, 3, 64));
        assertFalse(batch.credit(3, 2, 64));
        assertFalse(batch.credit(4, 4, 64));
        assertFalse(batch.credit(0, 0, 64));
        assertTrue(batch.credit(3, 3, 64));
    }

    @Test
    void timeoutDoesNotReorder() {
        RequestTableBatch batch = new RequestTableBatch();
        batch.start(64, 64, 64);
        for (int i = 0; i < 600; i++) assertFalse(batch.ready(0));
        assertTrue(batch.timedOut());
        assertTrue(batch.pending());
    }
}
