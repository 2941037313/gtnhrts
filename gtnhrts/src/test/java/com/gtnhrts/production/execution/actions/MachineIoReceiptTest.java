package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MachineIoReceiptTest {
    @Test
    void allClicksInThisMoveNeedTheirOwnServerReply() {
        Object connection = new Object();
        PortClickReceipt r = PortClickReceipt.begin(connection, 5);
        try {
            PortClickReceipt.sent(connection, 5, (short) 8);
            r.capture(() -> {
                PortClickReceipt.sent(connection, 4, (short) 9);
                PortClickReceipt.sent(connection, 5, (short) 10);
                PortClickReceipt.sent(connection, 5, (short) 11);
            });
            assertTrue(r.waiting());
            PortClickReceipt.confirmed(new Object(), 5, (short) 10, true);
            PortClickReceipt.confirmed(connection, 4, (short) 10, false);
            PortClickReceipt.confirmed(connection, 5, (short) 8, false);
            PortClickReceipt.confirmed(connection, 5, (short) 11, true);
            assertTrue(r.waiting());
            assertFalse(r.rejected());
            PortClickReceipt.confirmed(connection, 5, (short) 10, true);
            assertFalse(r.waiting());
            PortClickReceipt.confirmed(connection, 5, (short) 10, false);
            assertFalse(r.rejected());
        } finally {
            r.clear();
        }
        assertFalse(PortClickReceipt.active());
    }

    @Test
    void rejectedClickStopsTheMoveEvenIfLaterClicksWereNotAcknowledged() {
        Object connection = new Object();
        PortClickReceipt r = PortClickReceipt.begin(connection, 7);
        try {
            r.capture(() -> {
                PortClickReceipt.sent(connection, 7, Short.MAX_VALUE);
                PortClickReceipt.sent(connection, 7, Short.MIN_VALUE);
            });
            PortClickReceipt.confirmed(connection, 7, Short.MAX_VALUE, false);
            assertTrue(r.rejected());
            assertFalse(r.waiting());
        } finally {
            r.clear();
        }
        PortClickReceipt next = PortClickReceipt.begin(connection, 7);
        try {
            PortClickReceipt.confirmed(connection, 7, Short.MIN_VALUE, false);
            assertFalse(next.rejected());
        } finally {
            next.clear();
        }
    }
}
