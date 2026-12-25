package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ext.ai.*;
import org.junit.jupiter.api.Test;
final class IdempotencyTest {
    @Test void requestIdApprovalAndReceiptReplayNeverDuplicateEffects() {
        ApprovalService a = new ApprovalService(); ToolRequestMachine m = new ToolRequestMachine(AiTestFixtures.registry(), a);
        ToolCallRequest w = AiTestFixtures.request("same", "ai.write", "block:1");
        assertEquals(ToolRequestState.PENDING, m.requestWithApproval(w, "ap", 1000));
        ToolCallRequest duplicateDifferent = AiTestFixtures.request("same", "ai.write", "other-target");
        assertEquals(ToolRequestState.PENDING, m.requestWithApproval(duplicateDifferent, "ap2", 1000));
        assertNull(a.binding("ap2")); assertEquals("APPROVAL_UNKNOWN", a.consume("ap2", duplicateDifferent, 5).code());
        assertTrue(m.decide("same", ApprovalDecision.APPROVED, true, 10).accepted()); assertFalse(m.decide("same", ApprovalDecision.APPROVED, true, 11).accepted());
        assertTrue(m.beginExecute("same", "ap", 12).accepted()); assertEquals("APPROVAL_REPLAY", a.consume("ap", w, 13).code());
        assertTrue(m.complete("same", ToolRequestState.SUCCEEDED, 14).accepted()); assertFalse(m.complete("same", ToolRequestState.SUCCEEDED, 15).accepted());
        int[] calls = {0};
        ToolGateway gateway = new ToolGateway(m, a, (r, id) -> { calls[0]++; return new ToolGateway.Receipt(true, ToolRequestState.SUCCEEDED, "ok"); });
        assertEquals("STATE_INVALID", gateway.execute("same", "ap", 16).code());
        assertEquals(0, calls[0]);
    }
    @Test void gatewayExceptionBecomesUncertainWithoutAutomaticRetry() {
        ToolRequestMachine m = new ToolRequestMachine(AiTestFixtures.registry(), new ApprovalService());
        m.request(AiTestFixtures.request("once", "ai.read", "x"));
        int[] calls = {0};
        ToolGateway throwing = new ToolGateway(m, new ApprovalService(), (r, id) -> { calls[0]++; throw new IllegalStateException("lost receipt"); });
        assertEquals(ToolRequestState.UNCERTAIN, throwing.execute("once", null, 1).state());
        assertEquals(1, calls[0]); assertFalse(throwing.execute("once", null, 2).accepted()); assertEquals(1, calls[0]);
        assertFalse(m.complete("once", ToolRequestState.SUCCEEDED, 3).accepted());
    }
}
