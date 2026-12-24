package com.gtnhrts.production.execution.gui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecoveryReceiptTest {
    @Test void resumeMustWaitForTheTickBarrierEvenAfterThePacketArrives() {
        var receipt = new ClickReceipts();
        var connection = new Object();
        var window = new Object();
        assertFalse(receipt.unsettled());
        assertTrue(receipt.arm(connection, window, 3, 2, 0, 1));
        receipt.sent(connection, 3, 2, 0, 1, (short) 10);
        assertTrue(receipt.finishSend(true));
        assertTrue(receipt.unsettled());
        receipt.confirmed(connection, 3, (short) 10, true);
        assertTrue(receipt.unsettled());
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipt.poll(connection, window, 3));
        assertFalse(receipt.unsettled());
        receipt.reset();
        receipt.beginOverlay(connection, window, 3);
        assertTrue(receipt.unsettled());
        receipt.sent(connection, 3, 2, 0, 1, (short) 11);
        receipt.endOverlay();
        receipt.confirmed(connection, 3, (short) 11, false);
        assertTrue(receipt.unsettled());
        receipt.reset();
        assertFalse(receipt.unsettled());
    }
}
