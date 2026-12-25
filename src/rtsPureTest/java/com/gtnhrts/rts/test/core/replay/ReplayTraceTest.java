package com.gtnhrts.rts.test.core.replay;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;
import org.junit.jupiter.api.Test;
final class ReplayTraceTest {
    static ReplayTrace sample() {
        ReplayEvent a = TraceRedactor.event(1, 1, "task", "task", "task-1", Map.of("operationKey", "op-1", "status", "SUBMITTED"));
        ReplayEvent b = TraceRedactor.event(2, 2, "receipt", "task", "task-1", Map.of("status", "SUCCEEDED", "messageKey", "rts.devtools.ok"));
        return new ReplayTrace("trace-1", List.of(a, b));
    }
    @Test void jsonlRoundTripDigestAndDeterminism() {
        ReplayTrace t = sample();
        String jsonl = t.toJsonl(); assertEquals(jsonl, sample().toJsonl());
        ReplayTrace parsed = ReplayTrace.fromJsonl(jsonl);
        assertEquals(t.traceId(), parsed.traceId()); assertEquals(t.events(), parsed.events());
        assertEquals(t.traceDigest(), parsed.traceDigest(), "digest depends on content, not parse path");
        assertEquals(64, t.traceDigest().length()); assertTrue(jsonl.startsWith("{\"formatVersion\":1,"));
    }
    @Test void newerVersionUnknownEventAndSequenceGapAreRejectedNotGuessed() {
        String jsonl = sample().toJsonl();
        IllegalArgumentException version = assertThrows(IllegalArgumentException.class, () -> ReplayTrace.fromJsonl(jsonl.replace("\"formatVersion\":1", "\"formatVersion\":2")));
        assertTrue(version.getMessage().contains("VERSION-TOO-NEW"));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class, () -> ReplayTrace.fromJsonl(jsonl.replace("\"kind\":\"task\"", "\"kind\":\"teleport\"")));
        assertTrue(unknown.getMessage().contains("UNKNOWN-EVENT"));
        IllegalArgumentException gap = assertThrows(IllegalArgumentException.class, () -> ReplayTrace.fromJsonl(jsonl.replace("\"seq\":2", "\"seq\":3")));
        assertTrue(gap.getMessage().contains("SEQUENCE"));
        assertThrows(IllegalArgumentException.class, () -> ReplayTrace.fromJsonl("{broken"));
        assertThrows(IllegalArgumentException.class, () -> new ReplayTrace("../bad", List.of()));
    }
    @Test void traceDiffReportsOrderedDifferencesAndFieldDiffIsDeterministic() {
        ReplayTrace left = sample();
        ReplayTrace right = new ReplayTrace("trace-2", List.of(left.events().get(0),
                TraceRedactor.event(2, 3, "receipt", "task", "task-1", Map.of("status", "FAILED", "messageKey", "rts.devtools.failed"))));
        TraceDiff diff = TraceDiff.compare(left, right);
        assertFalse(diff.equal());
        assertTrue(diff.report().contains("traceId: trace-1 -> trace-2"));
        assertTrue(diff.report().contains("tick: 2 -> 3"));
        assertTrue(diff.report().contains("status: SUCCEEDED -> FAILED"));
        assertTrue(TraceDiff.compare(left, sample()).equal());
        assertEquals(TraceDiff.compareFields("x", Map.of("a", "1"), Map.of("a", "2")).differences().get(0).left(), "1");
    }
}
