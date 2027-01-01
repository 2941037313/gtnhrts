package com.gtnhrts.interaction.click;

import static com.gtnhrts.interaction.click.ClickReceipts.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ClickReceiptsTest {
    private final Object connection = new Object(), container = new Object();
    private final ClickReceipts batch = new ClickReceipts();

    @Test void lostWindowReportKeepsOriginalSlotAndReply() {
        click(1);
        batch.confirmed(connection, 12, (short) 1, true);
        batch.poll(connection, new Object(), 0);
        assertTrue(batch.reviewDetail().contains("window=12"));
        assertTrue(batch.reviewDetail().contains("accepted=1/1"));
        assertTrue(batch.reviewDetail().contains("slot=42"));
        batch.reset();
        assertFalse(batch.reviewDetail().contains("slot=42"));
    }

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

    @Test void rejectionNeedsAFullWindowThenCursorOnTheSameLinkAndContainer() {
        click(12);
        batch.expect(42, () -> true, true);
        batch.expect(-1, () -> true, true);
        batch.windowApplied(connection, container, 12); // earlier inventory update
        batch.confirmed(connection, 12, (short) 12, false);
        assertFalse(batch.canContinue());
        batch.windowApplied(new Object(), container, 12);
        batch.windowApplied(connection, new Object(), 12);
        batch.windowApplied(connection, container, 7);
        batch.cursorApplied(connection, container);
        assertEquals(PENDING, batch.poll(connection, container, 12));
        batch.windowApplied(connection, container, 12);
        batch.cursorApplied(new Object(), container);
        batch.cursorApplied(connection, new Object());
        assertEquals(PENDING, batch.poll(connection, container, 12));
        batch.cursorApplied(connection, container);
        assertEquals(RESYNCED, batch.poll(connection, container, 12));
        assertFalse(batch.allowBurst(connection));
        batch.reset();
        assertFalse(batch.unsettled());
    }

    @Test void resyncMustMatchTheFinalStateOfEveryTouchedSlotAndCursor() {
        for (int mismatch : new int[] { -1, 42, 43, 99 }) {
            batch.reset();
            click(1);
            batch.expect(42, () -> mismatch != 42, true);
            batch.expect(-1, () -> false, true);
            click(2);
            batch.expect(43, () -> mismatch != 43, true);
            batch.expect(-1, () -> mismatch != -1, true);
            batch.confirmed(connection, 12, (short) 1, true);
            batch.confirmed(connection, 12, (short) 2, false);
            batch.windowApplied(connection, container, 12);
            batch.cursorApplied(connection, container);
            assertEquals(mismatch == 99 ? RESYNCED : REJECTED, batch.poll(connection, container, 12));
        }
    }

    @Test void missingResyncOrAReplacedWindowNeverCreditsARejectedClick() {
        click(7);
        batch.expect(-1, () -> true, true);
        batch.confirmed(connection, 12, (short) 7, false);
        batch.windowApplied(connection, container, 12);
        for (int i=1; i<ClickReceipts.TIMEOUT; i++) assertEquals(PENDING, batch.poll(connection, container, 12));
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
        batch.cursorApplied(connection, container);
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
        batch.reset();
        click(8);
        batch.expect(-1, () -> true, true);
        batch.confirmed(connection, 12, (short) 8, false);
        batch.windowApplied(connection, container, 12);
        batch.cursorApplied(connection, container);
        assertEquals(UNKNOWN, batch.poll(connection, new Object(), 12));
    }

    @Test void evenAnAcceptedReplyCannotSettleAReplacedContainerWithTheSameId() {
        click(4);
        batch.confirmed(connection, 12, (short) 4, true);
        assertEquals(UNKNOWN, batch.poll(connection, new Object(), 12));
        assertTrue(batch.failureReason(connection, new Object(), 12).contains("被替换"));
        assertTrue(batch.failureReason(connection, container, 0).contains("12 → 0"));
        batch.reset();
        click(5);
        assertEquals(UNKNOWN, batch.poll(new Object(), container, 12));
        assertTrue(batch.failureReason(new Object(), container, 12).contains("连接已切换"));
    }

    @Test void timeoutCannotBeRetriedOrConvertedByLateReplies() {
        click(-1);
        for (int i = 1; i < ClickReceipts.TIMEOUT; i++) assertEquals(PENDING, batch.poll(connection, container, 12));
        assertEquals(UNKNOWN, batch.poll(connection, container, 12));
        assertTrue(batch.failureReason(connection, container, 12).contains("超时"));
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

    private void acceptedAfter(int age) {
        click(1);
        for (int i = 0; i < age; i++) assertEquals(PENDING, batch.poll(connection, container, 12));
        batch.confirmed(connection, 12, (short) 1, true);
        assertEquals(CONFIRMED, batch.poll(connection, container, 12));
        batch.reset();
    }

    @Test void twoConsecutiveSlowBatchesDisableBurstForTwoFastConfirmations() {
        acceptedAfter(8);
        acceptedAfter(7);
        acceptedAfter(9);
        assertTrue(batch.allowBurst(connection));
        acceptedAfter(8);
        assertFalse(batch.allowBurst(connection));
        assertTrue(batch.allowBurst(new Object()));
        acceptedAfter(0);
        assertFalse(batch.allowBurst(connection));
        acceptedAfter(0);
        assertTrue(batch.allowBurst(connection));
    }

    @Test void rejectionImmediatelyNeedsFourFastConfirmations() {
        click(1);
        batch.confirmed(connection, 12, (short) 1, false);
        assertFalse(batch.allowBurst(connection));
        batch.reset();
        for (int i = 0; i < 4; i++) {
            assertFalse(batch.allowBurst(connection));
            acceptedAfter(0);
        }
        assertTrue(batch.allowBurst(connection));
    }
}
