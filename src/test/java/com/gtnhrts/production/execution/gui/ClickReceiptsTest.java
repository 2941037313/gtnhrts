package com.gtnhrts.production.execution.gui;

import static com.gtnhrts.production.execution.gui.ClickReceipts.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ClickReceiptsTest {
    private final Object connection = new Object(), container = new Object();
    private final ClickReceipts batch = new ClickReceipts();

    private void click(int action) {
        assertTrue(batch.arm(connection, container, 12, 42, 0, 0));
        batch.sent(connection, 12, 42, 0, 0, (short) action);
        assertTrue(batch.finishSend(true));
    }

    @Test void burstWaitsForEveryIdAndIgnoresUnrelatedOrDuplicatePackets() {
        assertEquals(NOT_SENT, batch.poll(connection, container, 12));
        click(1);
        click(2);
        batch.confirmed(new Object(), 12, (short) 1, true);
        batch.confirmed(connection, 13, (short) 1, true);
        batch.confirmed(connection, 12, (short) 3, false);
        batch.confirmed(connection, 12, (short) 2, true);
        batch.confirmed(connection, 12, (short) 2, true);
        assertEquals(PENDING, batch.poll(connection, container, 12));
        batch.confirmed(connection, 12, (short) 1, true);
        assertEquals(CONFIRMED, batch.poll(connection, container, 12));
        batch.reset();
        assertEquals(NOT_SENT, batch.poll(connection, container, 12));
    }

    @Test void rejectionStopsTheQueueAndLateSuccessCannotReviveIt() {
        click(12);
        batch.confirmed(connection, 12, (short) 12, false);
        assertFalse(batch.arm(connection, container, 12, 1, 0, 0));
        batch.confirmed(connection, 12, (short) 12, true);
        assertEquals(REJECTED, batch.poll(connection, container, 12));
    }

    @Test void evenAnAcceptedReplyCannotSettleAReplacedContainerWithTheSameId() {
        click(4);
        batch.confirmed(connection, 12, (short) 4, true);
        assertEquals(UNKNOWN, batch.poll(connection, new Object(), 12));
        batch.reset();
        click(5);
        assertEquals(UNKNOWN, batch.poll(new Object(), container, 12));
    }

    @Test void timeoutCannotBeRetriedOrConvertedByLateReplies() {
        click(-1);
        for (int i = 1; i < ClickReceipts.TIMEOUT; i++) assertEquals(PENDING, batch.poll(connection, container, 12));
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
        batch.confirmed(connection, 12, (short) -1, true);
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
        assertFalse(batch.arm(connection, container, 12, 42, 0, 0));
    }

    @Test void mismatchedSendAndAmbiguousExceptionsNeverConfirm() {
        assertTrue(batch.arm(connection, container, 12, 42, 0, 0));
        batch.sent(connection, 12, 41, 0, 0, (short) 1);
        assertFalse(batch.finishSend(true));
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
        batch.reset();
        assertTrue(batch.arm(connection, container, 12, 42, 0, 0));
        batch.sent(connection, 12, 42, 0, 0, (short) 1);
        assertFalse(batch.finishSend(false));
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
    }

    @Test void lateRepliesSlowDownThisConnectionOnlyAndRecoverWithoutChangingSettings() {
        click(1);
        for (int i=0;i<6;i++) assertEquals(PENDING,batch.poll(connection,container,12));
        batch.confirmed(connection,12,(short)1,true);
        assertEquals(CONFIRMED,batch.poll(connection,container,12));
        batch.reset();
        assertFalse(batch.allowBurst(connection));
        assertTrue(batch.allowBurst(new Object()));
        for (short i=2;i<=5;i++) {
            click(i);
            batch.confirmed(connection,12,i,true);
            assertEquals(CONFIRMED,batch.poll(connection,container,12));
            batch.reset();
        }
        assertTrue(batch.allowBurst(connection));
    }
}
