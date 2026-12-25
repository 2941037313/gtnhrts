package com.gtnhrts.rts.test.core.replay;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;
import org.junit.jupiter.api.Test;
final class FaultDeterminismTest {
    @Test void fileDiskAndWindowFaultsNeverPretendSuccessOrOverwriteState() {
        ReplayTrace t = new ReplayTrace("faults", List.of(TraceRedactor.event(1, 1, "instruction", "instruction", "block-a", Map.of("operationKey", "op")),
                TraceRedactor.event(2, 2, "instruction", "instruction", "block-a", Map.of("operationKey", "op-2")),
                TraceRedactor.event(3, 3, "instruction", "instruction", "block-a", Map.of("operationKey", "op-3")),
                TraceRedactor.event(4, 4, "instruction", "instruction", "block-b", Map.of("operationKey", "op-4")),
                TraceRedactor.event(5, 5, "receipt", "task", "block-a", Map.of("status", "SUCCEEDED"))));
        ReplayPlan plan = new ReplayPlan("fault-plan", 7L, List.of(
                new FaultSpec(2, FaultKind.DISK_FULL, "block-a", 1),
                new FaultSpec(3, FaultKind.WRONG_WINDOW, "block-a", 1),
                new FaultSpec(4, FaultKind.NETWORK_TIMEOUT, "block-b", 1)), 0);
        ReplayPlayer player = new ReplayPlayer(); ReplayPlayer.Result r = player.replay(t, plan);
        assertEquals("ACCEPTED:op", r.steps().get(0).outcome()); assertEquals("PENDING", r.steps().get(0).state());
        assertEquals("ROLLED_BACK", r.steps().get(1).outcome()); assertEquals("PENDING", r.steps().get(1).state());
        assertEquals("NEEDS_ATTENTION", r.steps().get(2).outcome()); assertEquals("NEEDS_ATTENTION", r.steps().get(2).state());
        assertEquals("UNCERTAIN", r.steps().get(3).outcome()); assertEquals("UNCERTAIN", r.steps().get(3).state());
        assertEquals("LATE_RECEIPT_DROPPED", r.steps().get(4).outcome(), "uncertain is reconciliation-only, not success");
        assertEquals(3, r.injected());
        ReplayPlayer.Result again = player.replay(ReplayTrace.fromJsonl(t.toJsonl()), plan);
        assertEquals(r.resultDigest(), again.resultDigest()); assertEquals(r.steps(), again.steps());
    }
    @Test void faultBudgetIsDeterministicAndNeverExceedsCount() {
        ReplayTrace t = new ReplayTrace("budget", List.of(
                TraceRedactor.event(1, 1, "instruction", "instruction", "a", Map.of("operationKey", "1")),
                TraceRedactor.event(2, 1, "instruction", "instruction", "b", Map.of("operationKey", "2")),
                TraceRedactor.event(3, 2, "instruction", "instruction", "a", Map.of("operationKey", "3"))));
        ReplayPlan plan = new ReplayPlan("budget", 1L, List.of(new FaultSpec(1, FaultKind.WINDOW_REJECT, "*", 1)), 0);
        ReplayPlayer.Result r = new ReplayPlayer().replay(t, plan);
        assertEquals("REJECTED_WINDOW", r.steps().get(0).outcome()); assertEquals("ACCEPTED:2", r.steps().get(1).outcome());
        assertEquals("ACCEPTED:3", r.steps().get(2).outcome()); assertEquals(1, r.injected());
        ReplayPlayer.Result repeat = new ReplayPlayer().replay(t, plan); assertEquals(r.steps(), repeat.steps());
    }
    @Test void allFaultKindsAreRepresentedAndEmergencyCancelNeverResume() {
        assertEquals(16, FaultKind.values().length);
        ReplayTrace t = new ReplayTrace("stop", List.of(
                TraceRedactor.event(1, 1, "instruction", "instruction", "op", Map.of("operationKey", "op")),
                TraceRedactor.event(2, 2, "instruction", "instruction", "op", Map.of("operationKey", "op2"))));
        ReplayPlan plan = new ReplayPlan("stop", 1L, List.of(new FaultSpec(2, FaultKind.EMERGENCY_STOP, "op", 1)), 0);
        ReplayPlayer.Result r = new ReplayPlayer().replay(t, plan);
        assertEquals("PENDING", r.steps().get(0).state()); assertEquals("CANCELLED", r.steps().get(1).state());
        assertEquals("STOPPED_WITHOUT_REPLAY", r.steps().get(1).outcome());
    }
}
