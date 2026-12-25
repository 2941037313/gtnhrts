package com.gtnhrts.rts.addons.ai.core;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ext.ai.*;
import org.junit.jupiter.api.Test;
final class CancelServiceTest {
    @Test void unsubmittedCancelsSubmittedFlagsOnlyAndTerminalIsIdempotent() {
        ToolRequestMachine m = new ToolRequestMachine(AiTestFixtures.registry(), new ApprovalService()); CancelService c = new CancelService(m);
        assertTrue(c.cancel("missing").isEmpty());
        m.requestWithApproval(AiTestFixtures.request("pending", "ai.write", "x"), "pendingApproval", 1000);
        m.requestWithApproval(AiTestFixtures.request("approved", "ai.write", "y"), "ap", 1000);
        m.decide("approved", ApprovalDecision.APPROVED, true, 10);
        assertEquals(ToolRequestState.CANCELLED, c.cancel("pending").orElseThrow().state());
        assertEquals(ToolRequestState.CANCELLED, c.cancel("approved").orElseThrow().state());
        assertFalse(m.beginExecute("approved", "ap", 20).accepted());
        m.request(AiTestFixtures.request("exec", "ai.read", "z")); m.beginExecute("exec", null, 1);
        CancelReceipt during = c.cancel("exec").orElseThrow(); assertEquals(ToolRequestState.EXECUTING, during.state()); assertTrue(during.cancelRequested());
        assertEquals("CANCEL_REQUESTED_EXECUTING", during.code()); assertFalse(c.cancel("exec").orElseThrow().state() == ToolRequestState.CANCELLED);
        assertTrue(m.complete("exec", ToolRequestState.SUCCEEDED, 30).accepted()); assertEquals(ToolRequestState.SUCCEEDED, m.state("exec").orElseThrow());
        assertFalse(c.cancel("exec").orElseThrow().cancelRequested()); assertEquals("ALREADY_TERMINAL", c.cancel("exec").orElseThrow().code());
        m.request(AiTestFixtures.request("uncertain", "ai.read", "q")); m.beginExecute("uncertain", null, 1); m.complete("uncertain", ToolRequestState.UNCERTAIN, 2);
        assertFalse(m.beginExecute("uncertain", null, 3).accepted()); assertFalse(m.complete("uncertain", ToolRequestState.SUCCEEDED, 4).accepted());
    }
}
