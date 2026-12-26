package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.exec.*;
import org.junit.jupiter.api.Test;

final class ToolDurabilityTest {
    @Test
    void noToolRequirementSkipsDurabilityWithoutInventingDamage() {
        ToolDurabilityGuard.Verdict v = ToolDurabilityGuard.check(ToolDurabilityGuard.ToolState.none());
        assertTrue(v.allowed());
        assertEquals("no-tool-required", v.detail());
        assertEquals(-1, v.remainingAfter());
        assertTrue(ToolDurabilityGuard.afterReceipt(ToolDurabilityGuard.ToolState.none(), 0).allowed());
    }
    @Test
    void readableToolAcceptsExactSafeRemainderAndReportsArithmetic() {
        ToolDurabilityGuard.ToolState tool = ToolDurabilityGuard.ToolState.observed("test:shovel", 10, 2, 1);
        ToolDurabilityGuard.Verdict v = ToolDurabilityGuard.check(tool);
        assertTrue(v.allowed());
        assertEquals(8, v.remainingAfter());
        assertTrue(ToolDurabilityGuard.afterReceipt(tool, 1).allowed());
        assertEquals(1, ToolDurabilityGuard.afterReceipt(tool, 1).remainingAfter());
    }
    @Test
    void unknownUnreadableEmptyOrUnknownCostNeverAuthorizesDestruction() {
        for (ToolDurabilityGuard.ToolState tool : new ToolDurabilityGuard.ToolState[]{
                new ToolDurabilityGuard.ToolState(true, false, "", -1, 1, 1),
                new ToolDurabilityGuard.ToolState(true, true, "", 10, 1, 1),
                new ToolDurabilityGuard.ToolState(true, true, "test:shovel", -1, 1, 1),
                new ToolDurabilityGuard.ToolState(true, true, "test:shovel", 0, 1, 1),
                new ToolDurabilityGuard.ToolState(true, true, "test:shovel", 10, 0, 1)}) {
            ToolDurabilityGuard.Verdict v = ToolDurabilityGuard.check(tool);
            assertFalse(v.allowed(), tool.toString());
            assertEquals(CropExecDiagnostics.TOOL_DURABILITY, v.code());
            assertEquals("RTS-CROPS-105", v.code());
        }
    }
    @Test
    void toolWouldReachThresholdOrBreakOnlyCalculatesRemainderAndRejects() {
        ToolDurabilityGuard.Verdict threshold = ToolDurabilityGuard.check(
                ToolDurabilityGuard.ToolState.observed("test:shovel", 2, 2, 1));
        assertFalse(threshold.allowed());
        assertEquals(0, threshold.remainingAfter());
        assertEquals("insufficient-remaining", threshold.detail());
        ToolDurabilityGuard.Verdict broken = ToolDurabilityGuard.check(
                ToolDurabilityGuard.ToolState.observed("test:shovel", 1, 2, 0));
        assertFalse(broken.allowed());
        assertEquals(0, broken.remainingAfter());
    }
    @Test
    void postReceiptToolDamageCanStopFurtherActionWithoutUndoingConfirmedResult() {
        ToolDurabilityGuard.ToolState tool = ToolDurabilityGuard.ToolState.observed("test:shovel", 10, 2, 1);
        ToolDurabilityGuard.Verdict v = ToolDurabilityGuard.afterReceipt(tool, 0);
        assertFalse(v.allowed());
        assertEquals(CropExecDiagnostics.TOOL_DURABILITY, v.code());
        assertEquals(0, v.remainingAfter());
        assertFalse(ToolDurabilityGuard.afterReceipt(tool, -1).allowed());
    }
}
