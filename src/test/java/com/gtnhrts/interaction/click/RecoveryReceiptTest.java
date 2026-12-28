package com.gtnhrts.interaction.click;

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

    @Test void interruptedSecondSendCannotReuseThePreviousAcceptanceAsWindowLoss() {
        var receipt = new ClickReceipts();
        var connection = new Object();
        var window = new Object();
        assertTrue(receipt.arm(connection, window, 42, 3, 0, 1));
        receipt.sent(connection, 42, 3, 0, 1, (short) 1);
        assertTrue(receipt.finishSend(true));
        receipt.confirmed(connection, 42, (short) 1, true);
        assertFalse(receipt.allAcceptedOnSameConnection(connection), "The original window is still open");
        assertTrue(receipt.arm(connection, window, 42, 4, 0, 1));
        assertFalse(receipt.finishSend(false));
        assertEquals(ClickReceipts.Outcome.UNKNOWN, receipt.poll(connection, new Object(), 0));
        assertFalse(receipt.allAcceptedOnSameConnection(connection));
    }

    @Test void allAcceptedOnSameConnectionAllowsRecoveryAfterWindowLossOnlyWhenFullyAccepted() {
        var receipt = new ClickReceipts();
        var connection = new Object();
        var otherConnection = new Object();
        var window42 = new Object();
        var playerWindow = new Object();

        // 1. 服务端已接受本次点击（accepted=1/1），随后窗口 42 丢失切回 window 0
        assertTrue(receipt.arm(connection, window42, 42, 3, 0, 1));
        receipt.sent(connection, 42, 3, 0, 1, (short) 1);
        assertTrue(receipt.finishSend(true));
        receipt.confirmed(connection, 42, (short) 1, true);
        assertEquals(ClickReceipts.Outcome.UNKNOWN, receipt.poll(connection, playerWindow, 0));
        assertTrue(receipt.allAcceptedOnSameConnection(connection), "同连接全部点击已获 S32 确认时应允许对账恢复");
        assertFalse(receipt.allAcceptedOnSameConnection(otherConnection), "跨连接绝不允许沿用旧确认");
        receipt.reset();

        // 2. 未收到 S32 确认即丢窗 -> 绝不允许对账放行
        assertTrue(receipt.arm(connection, window42, 42, 3, 0, 1));
        receipt.sent(connection, 42, 3, 0, 1, (short) 2);
        assertTrue(receipt.finishSend(true));
        assertEquals(ClickReceipts.Outcome.UNKNOWN, receipt.poll(connection, playerWindow, 0));
        assertFalse(receipt.allAcceptedOnSameConnection(connection));
        receipt.reset();

        // 3. 服务端拒绝（S32 false）-> 绝不允许对账放行
        assertTrue(receipt.arm(connection, window42, 42, 3, 0, 1));
        receipt.sent(connection, 42, 3, 0, 1, (short) 3);
        assertTrue(receipt.finishSend(true));
        receipt.confirmed(connection, 42, (short) 3, false);
        assertFalse(receipt.allAcceptedOnSameConnection(connection));
        receipt.reset();
    }
}
