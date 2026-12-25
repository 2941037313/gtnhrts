package com.gtnhrts.rts.test.ui.core.runtime;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.*;
import org.junit.jupiter.api.Test;
class UiCommandResultTest {
    @Test void duplicatePendingIsRejectedAndStaleOrPendingAckNeverCompletesEarly() {
        var sink = new UiInputRoutingTest.Sink(); CommandTracker t = new CommandTracker(UiRuntimeConfig.standard(), sink);
        UiCommand cmd = new UiCommand("r1", CommandOrigin.PLAYER_UI, "task.start", Map.of(), null, false);
        var begin = t.begin(cmd, 10, 5); assertTrue(begin.started()); assertTrue(begin.command().pending()); assertEquals(210, begin.command().deadlineTick());
        var dup = t.begin(cmd, 11, 5); assertFalse(dup.started()); assertEquals("RTS-UI-003", dup.code()); assertEquals("rts.ui.runtime.requestPending", dup.messageKey()); assertEquals("RTS-UI-003", sink.events.get(0).reasonCode());
        assertEquals(CommandTracker.ResultOutcome.ACCEPTED_PENDING, t.onResult(new UiResult("r1", true, "", "", true, "5", null), 5)); assertTrue(t.find("r1").orElseThrow().pending());
        assertEquals(CommandTracker.ResultOutcome.DISCARDED_STALE, t.onResult(new UiResult("r1", true, "", "", false, "4", null), 5)); assertTrue(t.find("r1").orElseThrow().pending());
        assertEquals(CommandTracker.ResultOutcome.DISCARDED_STALE, t.onResult(new UiResult("r1", true, "", "", false, "5", null), 6)); assertTrue(t.find("r1").orElseThrow().pending());
        var done = t.onResult(new UiResult("r1", true, "", "", false, "5", Map.of("ok", true)), 5); assertEquals(CommandTracker.ResultOutcome.COMPLETED, done); assertFalse(t.find("r1").orElseThrow().pending());
        assertEquals(CommandTracker.ResultOutcome.ALREADY_COMPLETED, t.onResult(new UiResult("r1", true, "", "", false, "5", null), 5));
        assertEquals("RTS-UI-008", sink.events.get(sink.events.size()-1).reasonCode());
    }
    @Test void timeoutProducesUnknownOutcomeFailureNeverSuccessAndDoesNotRetry() {
        var sink = new UiInputRoutingTest.Sink(); CommandTracker t = new CommandTracker(new UiRuntimeConfig(16,200), sink);
        UiCommand cmd = new UiCommand("r2", CommandOrigin.PLAYER_UI, "task.cancel", Map.of("id","x"), null, true);
        assertTrue(t.begin(cmd, 50, 0).started());
        assertTrue(t.tick(249).isEmpty()); assertTrue(t.find("r2").orElseThrow().pending());
        List<PendingCommand> settled = t.tick(250); assertEquals(1, settled.size());
        UiResult r = settled.get(0).result(); assertFalse(r.ok()); assertFalse(r.pending()); assertEquals("RTS-UI-008", r.code()); assertEquals("rts.ui.runtime.outcomeUnknown", r.messageKey());
        assertFalse(t.find("r2").orElseThrow().pending()); assertEquals("RTS-UI-008", sink.events.get(0).reasonCode()); assertTrue(t.tick(1000).isEmpty()); assertEquals(1,t.all().size());
        assertThrows(IllegalArgumentException.class, () -> t.begin(cmd, -1, 0)); assertThrows(IllegalArgumentException.class, () -> t.tick(-1));
    }
}
