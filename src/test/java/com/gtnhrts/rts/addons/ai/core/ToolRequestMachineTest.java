package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ext.ai.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
final class ToolRequestMachineTest {
    @Test void writeNeedsApprovalAndOnlyRealReceiptsFinishExecuting() {
        ApprovalService a = new ApprovalService(); ToolRequestMachine m = new ToolRequestMachine(AiTestFixtures.registry(), a);
        ToolCallRequest read = AiTestFixtures.request("r", "ai.read", "x");
        assertEquals(ToolRequestState.APPROVED, m.request(read));
        assertTrue(m.beginExecute("r", null, 1).accepted()); assertEquals(ToolRequestState.EXECUTING, m.state("r").orElseThrow());
        assertFalse(m.beginExecute("r", null, 2).accepted()); assertFalse(m.complete("r", ToolRequestState.CANCELLED, 2).accepted());
        assertTrue(m.complete("r", ToolRequestState.SUCCEEDED, 3).accepted()); assertFalse(m.complete("r", ToolRequestState.FAILED, 4).accepted());
        ToolCallRequest w = AiTestFixtures.request("w", "ai.write", "t");
        assertEquals(ToolRequestState.PENDING, m.requestWithApproval(w, "ap", 100)); assertFalse(m.beginExecute("w", "ap", 10).accepted());
        assertFalse(m.decide("w", ApprovalDecision.APPROVED, false, 10).accepted());
        assertTrue(m.decide("w", ApprovalDecision.APPROVED, true, 11).accepted()); assertEquals(ToolRequestState.APPROVED, m.state("w").orElseThrow());
        assertFalse(m.beginExecute("w", "wrong", 12).accepted());
        assertTrue(m.beginExecute("w", "ap", 12).accepted()); assertEquals(ToolRequestState.EXECUTING, m.state("w").orElseThrow());
        assertTrue(m.complete("w", ToolRequestState.UNCERTAIN, 13).accepted()); assertFalse(m.beginExecute("w", "ap", 14).accepted());
    }
    @Test void disableCancelsUnsubmittedMarksSubmittedUncertainAndBlocksNewWork() {
        ToolRequestMachine m = new ToolRequestMachine(AiTestFixtures.registry(), new ApprovalService());
        m.requestWithApproval(AiTestFixtures.request("pending", "ai.write", "a"), "apPending", 1000);
        m.requestWithApproval(AiTestFixtures.request("approved", "ai.write", "b"), "ap", 1000); m.decide("approved", ApprovalDecision.APPROVED, true, 5);
        m.request(AiTestFixtures.request("exec", "ai.read", "c")); m.beginExecute("exec", null, 5);
        m.request(AiTestFixtures.request("done", "ai.read", "d")); m.beginExecute("done", null, 5); m.complete("done", ToolRequestState.SUCCEEDED, 6);
        Map<String, ToolRequestState> states = m.setModuleEnabled(false);
        assertEquals(ToolRequestState.CANCELLED, states.get("pending")); assertEquals(ToolRequestState.CANCELLED, states.get("approved"));
        assertEquals(ToolRequestState.UNCERTAIN, states.get("exec")); assertEquals(ToolRequestState.SUCCEEDED, states.get("done"));
        assertEquals(ToolRequestState.CANCELLED, m.request(AiTestFixtures.request("new", "ai.read", "e")));
        assertFalse(m.state("new").isPresent()); assertFalse(m.complete("exec", ToolRequestState.SUCCEEDED, 7).accepted());
        m.setModuleEnabled(true); assertTrue(m.moduleEnabled()); assertEquals(ToolRequestState.APPROVED, m.request(AiTestFixtures.request("new", "ai.read", "e")));
    }
}
