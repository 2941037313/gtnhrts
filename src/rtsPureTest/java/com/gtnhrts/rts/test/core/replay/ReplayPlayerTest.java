package com.gtnhrts.rts.test.core.replay;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;
import org.junit.jupiter.api.Test;
final class ReplayPlayerTest {
    private static ReplayTrace trace(ReplayEvent... events) { return new ReplayTrace("p", List.of(events)); }
    private static ReplayPlan plan(String id) { return new ReplayPlan(id, 130L, List.of(), 1000L); }
    @Test void taskReceiptAndLateReceiptAreFoldedByRealReceiptOnly() {
        ReplayTrace t = trace(TraceRedactor.event(1, 1, "task", "task", "task-1", Map.of("operationKey", "op-1")),
                TraceRedactor.event(2, 2, "receipt", "task", "task-1", Map.of("status", "SUCCEEDED")),
                TraceRedactor.event(3, 3, "receipt", "task", "task-1", Map.of("status", "FAILED")));
        ReplayPlayer.Result r = new ReplayPlayer().replay(t, plan("basic"));
        assertEquals("ACCEPTED:op-1", r.steps().get(0).outcome()); assertEquals("PENDING", r.steps().get(0).state());
        assertEquals("RECEIPT_RECORDED", r.steps().get(1).outcome()); assertEquals("SUCCEEDED", r.steps().get(1).state());
        assertEquals("LATE_RECEIPT_DROPPED", r.steps().get(2).outcome()); assertEquals("SUCCEEDED", r.steps().get(2).state());
        assertEquals(64, r.resultDigest().length()); assertEquals(0, r.injected());
    }
    @Test void cancellationOnlyStopsUnsubmittedAndDoesNotResurrect() {
        ReplayTrace t = trace(TraceRedactor.event(1, 1, "instruction", "instruction", "op", Map.of("operationKey", "op")),
                TraceRedactor.event(2, 2, "cancel", "control", "op", Map.of()), TraceRedactor.event(3, 3, "instruction", "instruction", "op", Map.of("operationKey", "op-2")));
        ReplayPlayer.Result r = new ReplayPlayer().replay(t, plan("cancel"));
        assertEquals("PENDING", r.steps().get(0).state()); assertEquals("CANCELLED", r.steps().get(1).state());
        assertEquals("IGNORED_TERMINAL", r.steps().get(2).outcome()); assertEquals("CANCELLED", r.steps().get(2).state());
    }
    @Test void samePlanProducesIdenticalDigestAndClockIdsRandomAreFixed() {
        ReplayPlayer p = new ReplayPlayer(); ReplayTrace t = ReplayTraceTest.sample();
        ReplayPlayer.Result a = p.replay(t, plan("same")), b = p.replay(ReplayTrace.fromJsonl(t.toJsonl()), plan("same"));
        assertEquals(a.resultDigest(), b.resultDigest()); assertEquals(a.steps(), b.steps()); assertEquals(a.traceDigest(), t.traceDigest());
        ReplayPlan plan = new ReplayPlan("det", 42L, List.of(), 10L);
        assertArrayEquals(plan.randomSequence(5), new ReplayPlan("det", 42L, List.of(), 99L).randomSequence(5));
        assertEquals(List.of("id-000001", "id-000002"), plan.deterministicIds(2));
        ReplayClock c = plan.clock(); assertEquals(10, c.epochMillis()); c.advanceTicks(2); assertEquals(2, c.tick()); assertEquals(110, c.epochMillis());
        assertNotEquals(a.resultDigest(), p.replay(t, new ReplayPlan("other", 1L, List.of(), 0)).resultDigest());
        ReplayTrace invalid = new ReplayTrace("bad", List.of(TraceRedactor.event(1, 1, "teleport", "x", "y", Map.of())));
        assertThrows(IllegalArgumentException.class, () -> p.replay(invalid, plan("bad")));
    }
}
