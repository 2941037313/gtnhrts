package com.gtnhrts.rts.test.autocore.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.rts.test.autocore.production.driver.ProductionDriverStateTest.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.autocore.production.driver.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class PauseRecoveryTest {
    private final PauseResumePolicy pauses = new PauseResumePolicy();
    @Test void pauseNeverCancelsActiveMachineAndDoublePauseIsIdempotentRejected() {
        PauseResumePolicy.Decision d = pauses.pause(order(OrderState.RUNNING));
        assertTrue(d.accepted()); assertEquals(OrderState.PAUSED, d.nextState()); assertTrue(d.stopNewActions()); assertTrue(d.keepInFlight());
        PauseResumePolicy.Decision again = pauses.pause(order(OrderState.PAUSED)); assertFalse(again.accepted()); assertEquals(OrderState.PAUSED, again.nextState()); assertEquals("RTS-EXEC-028", again.code());
        assertFalse(pauses.pause(order(OrderState.COMPLETED)).accepted()); assertEquals("RTS-EXEC-030", pauses.pause(order(OrderState.COMPLETED)).code());
    }
    @Test void resumeOnlyPausedOrRecoveringNeverBypassesNeedsAttention() {
        PauseResumePolicy.Decision ok = pauses.resume(order(OrderState.PAUSED)); assertTrue(ok.accepted()); assertEquals(OrderState.RUNNING, ok.nextState());
        assertTrue(pauses.resume(order(OrderState.RECOVERING)).accepted());
        PauseResumePolicy.Decision blocked = pauses.resume(order(OrderState.NEEDS_ATTENTION)); assertFalse(blocked.accepted()); assertEquals("RTS-EXEC-027", blocked.code());
    }
    @Test void emergencyStopStopsNewWorkAndPreservesInFlightEvidenceState() {
        PauseResumePolicy.Decision d = pauses.emergencyStop(order(OrderState.RUNNING));
        assertTrue(d.accepted()); assertEquals(OrderState.NEEDS_ATTENTION, d.nextState()); assertTrue(d.stopNewActions()); assertTrue(d.keepInFlight()); assertEquals("RTS-EXEC-027", d.code());
        assertFalse(pauses.emergencyStop(order(OrderState.CANCELLED)).accepted());
    }
    @Test void recoveryUsesFormulaAndNeverReplaysUnconfirmedOrRevivesTerminalOrders() {
        RecoveryPlanner p = new RecoveryPlanner();
        RecoveryPlanner.Recovery d = p.plan(OrderState.RUNNING, 10, 2L, 6L, 3, false, false, 50L);
        assertEquals(OrderState.RECOVERING, d.state()); assertEquals(6, d.remaining()); assertTrue(d.replan()); assertFalse(d.replayAllowed()); assertFalse(d.needsAttention());
        RecoveryPlanner.Recovery unknown = p.plan(OrderState.RUNNING, 10, 2L, 9L, 6, true, false, 50L);
        assertEquals(OrderState.NEEDS_ATTENTION, unknown.state()); assertTrue(unknown.needsAttention()); assertFalse(unknown.replan()); assertFalse(unknown.replayAllowed());
        assertEquals(OrderState.COMPLETED, p.plan(OrderState.COMPLETED, 5, 0, 4, 5, false, false, 1).state());
        assertEquals(OrderState.PAUSED, p.plan(OrderState.PAUSED, 5, 0, 4, 1, false, false, 1).state());
        assertEquals(0, p.remaining(5, 10, 20)); assertEquals(3, p.remaining(5, 10, 12));
        assertThrows(IllegalArgumentException.class, () -> p.plan(OrderState.RUNNING, -1, 0, 0, 0, false, false, 1));
    }
    @Test void cancelReportTruthfullyListsRetainedClaimsUnconfirmedLeftoversOutstandingWithoutReplay() {
        DriverCancelPolicy policy = new DriverCancelPolicy();
        Receipt unknownReceipt = receipt("r-unknown", ReceiptKind.COLLECT, ReceiptStatus.UNCONFIRMED, 2);
        MachineRun run = new MachineRun("run-1", "station-1", "minecraft:stone", 1, MachinePhase.WAIT, List.of(),
                new OutputOwner("order-1", 0, "claim-1"), Map.of(), Map.of(), Map.of(), 1L);
        StageRun active = new StageRun(0, "stage-0", 7, StageState.COLLECTING, Optional.of("station-a"), Optional.empty(), Optional.of(run), List.of(unknownReceipt), 0);
        DriverCancelPolicy.Facts facts = new DriverCancelPolicy.Facts(List.of(active), List.of("claim-released"), List.of(), List.of("ae2-req-1", "lp-order-1"), List.of());
        DriverCancelPolicy.Decision d = policy.cancel(order(OrderState.RUNNING), facts);
        assertTrue(d.accepted()); assertEquals(OrderState.NEEDS_ATTENTION, d.state()); assertTrue(d.stopNewActions()); assertFalse(d.replayAllowed());
        CancelReport r = d.report(); assertTrue(r.recoveryRequired()); assertEquals(List.of("claim-released"), r.releasedClaims());
        assertTrue(r.inFlightUnconfirmed().contains("r-unknown")); assertTrue(r.machineLeftovers().contains("run-1"));
        assertEquals(List.of("ae2-req-1", "lp-order-1"), r.outstandingOrders());
        assertFalse(policy.cancel(order(OrderState.RUNNING), new DriverCancelPolicy.Facts(List.of(), List.of("claim-ok"), List.of(), List.of(), List.of())).report().recoveryRequired());
        assertEquals(OrderState.CANCELLED, policy.cancel(order(OrderState.RUNNING), new DriverCancelPolicy.Facts(List.of(), List.of("claim-ok"), List.of(), List.of(), List.of())).state());
        assertFalse(policy.cancel(order(OrderState.COMPLETED), facts).accepted());
    }
}
