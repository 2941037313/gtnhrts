package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ext.ai.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
final class ApprovalBindingTest {
    @Test void hashIsOrderIndependentButEveryBoundFieldMatters() {
        assertEquals(ApprovalService.hashCanonical(Map.of("b", "2", "a", "1")), ApprovalService.hashCanonical(new java.util.LinkedHashMap<>(Map.of("a", "1", "b", "2"))));
        assertEquals(64, ApprovalService.hashCanonical(Map.of("x", "y")).length());
        ToolCallRequest w = AiTestFixtures.request("w", "ai.write", "block:1");
        ApprovalBinding b = ApprovalService.bind("a", w, 1000);
        assertEquals(b, ApprovalService.bind("a", AiTestFixtures.request("w", "ai.write", "block:1"), 1000));
        assertNotEquals(b.argsHash(), ApprovalService.bind("a", new ToolCallRequest("w", "c", "ai.write", "block:1", 2, "world", Map.of("secretArg", "changed"), w.plan(), w.playerId(), w.sessionId()), 1000).argsHash());
        assertNotEquals(b.planHash(), ApprovalService.bind("a", new ToolCallRequest("w", "c", "ai.write", "block:1", 2, "world", w.args(), Map.of("command", "other"), w.playerId(), w.sessionId()), 1000).planHash());
    }
    @Test void onlyHumanCanApproveAndBindingIsSingleUseUnexpired() {
        ApprovalService s = new ApprovalService(); ToolCallRequest w = AiTestFixtures.request("w", "ai.write", "block:1");
        assertTrue(s.createPending("a", w, 1000)); assertFalse(s.createPending("a", w, 2000));
        assertFalse(s.decide("a", ApprovalDecision.APPROVED, false, 10).allowed());
        assertEquals("APPROVAL_UNAUTHORIZED", s.decide("a", ApprovalDecision.APPROVED, false, 10).code());
        assertTrue(s.decide("a", ApprovalDecision.APPROVED, true, 10).allowed());
        ToolCallRequest wrongQty = new ToolCallRequest("w", "c", "ai.write", "block:1", 3, "world", w.args(), w.plan(), w.playerId(), w.sessionId());
        assertEquals("APPROVAL_MISMATCH", s.consume("a", wrongQty, 20).code());
        assertTrue(s.consume("a", w, 20).allowed()); assertEquals("APPROVAL_REPLAY", s.consume("a", w, 21).code());
        assertTrue(s.createPending("b", AiTestFixtures.request("w2", "ai.write", "x"), 100));
        assertTrue(s.decide("b", ApprovalDecision.APPROVED, true, 50).allowed());
        assertEquals("APPROVAL_EXPIRED", s.consume("b", AiTestFixtures.request("w2", "ai.write", "x"), 101).code());
        assertTrue(s.createPending("d", AiTestFixtures.request("w3", "ai.destroy", "x"), 1000));
        assertFalse(s.decide("d", ApprovalDecision.DENIED, true, 10).allowed()); assertEquals("APPROVAL_REPLAY", s.consume("d", AiTestFixtures.request("w3", "ai.destroy", "x"), 11).code());
    }
}
