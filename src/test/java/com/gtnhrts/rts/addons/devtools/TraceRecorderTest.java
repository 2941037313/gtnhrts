package com.gtnhrts.rts.addons.devtools;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;
import org.junit.jupiter.api.Test;
final class TraceRecorderTest {
    @Test void ringIsBoundedCountsDropsAndKeepsOnlyRedactedStructure() {
        TraceRecorder r = new TraceRecorder(3);
        assertFalse(r.attached()); assertFalse(r.detach()); assertEquals(3, r.capacity());
        for (int i = 1; i <= 5; i++) r.record(TraceRedactor.event(i, i, "task", "task", "task-" + i,
                Map.of("operationKey", "op-" + i, "address", "play.example.invalid", "x", "12345")));
        assertEquals(3, r.size()); assertEquals(2, r.dropped());
        ReplayTrace snapshot = r.snapshot("bounded");
        assertEquals(List.of(3L, 4L, 5L), snapshot.events().stream().map(ReplayEvent::seq).toList());
        for (ReplayEvent e : snapshot.events()) { assertEquals("***", e.redactedFields().get("address")); assertFalse(e.redactedFields().containsKey("x")); }
        String json = snapshot.toJsonl(); assertFalse(json.contains("play.example.invalid")); assertFalse(json.contains("12345"));
        assertEquals(snapshot.traceDigest(), ReplayTrace.fromJsonl(json).traceDigest());
        r.clear(); assertEquals(0, r.size()); assertEquals(0, r.dropped());
    }
    @Test void deterministicFaultInjectorExhaustsBudgetsAndNeverTouchesRealResources() {
        FaultSpec reject = new FaultSpec(0, FaultKind.WINDOW_REJECT, "window-1", 1);
        FaultSpec timeout = new FaultSpec(5, FaultKind.NETWORK_TIMEOUT, "*", 2);
        FaultInjector f = new FaultInjector(List.of(reject, timeout));
        assertEquals(Optional.of(FaultKind.WINDOW_REJECT), f.take(0, "window-1"));
        assertEquals(Optional.empty(), f.take(0, "window-1")); assertEquals(0, f.remaining(reject));
        assertEquals(Optional.empty(), f.take(0, "other")); assertEquals(2, f.remaining(timeout));
        assertEquals(Optional.of(FaultKind.NETWORK_TIMEOUT), f.take(5, "any")); assertEquals(Optional.of(FaultKind.NETWORK_TIMEOUT), f.take(5, "other"));
        assertEquals(Optional.empty(), f.take(5, "any")); assertEquals(0, f.remaining(timeout));
        FaultInjector clone = new FaultInjector(List.of(reject, timeout)); clone.take(0, "window-1"); assertEquals(0, clone.remaining(reject));
        assertEquals(2, new FaultInjector(List.copyOf(f.specs())).remaining(timeout));
        assertEquals(16, FaultKind.values().length);
    }
}
