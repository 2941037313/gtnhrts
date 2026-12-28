package com.gtnhrts.rts.test.autocore.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.autocore.production.driver.ReplanTrigger;
import org.junit.jupiter.api.Test;

final class ReplanTriggerTest {
    private final ReplanTrigger gate = new ReplanTrigger();
    @Test void readyMatchingFreshGenerationIsOnlyExecutableCase() {
        ReplanTrigger.Trigger run = gate.evaluate(PlanStatus.READY, true, false, true);
        assertTrue(run.executable()); assertEquals(ReplanTrigger.Kind.EXECUTE, run.kind()); assertEquals("", run.code());
        assertFalse(run.replan()); assertFalse(run.shortageProof());
        assertEquals(ReplanTrigger.Kind.DISCARD_STALE, gate.evaluate(PlanStatus.READY, false, false, true).kind());
        assertEquals("RTS-EXEC-018", gate.evaluate(PlanStatus.READY, false, false, true).code());
        assertFalse(gate.evaluate(PlanStatus.READY, false, false, true).executable());
        assertEquals(ReplanTrigger.Kind.CHANGED_ROUTE_OR_QUANTITY, gate.evaluate(PlanStatus.READY, true, true, true).kind());
        assertEquals("RTS-EXEC-006", gate.evaluate(PlanStatus.READY, true, true, true).code());
    }
    @Test void staleCancelledOrUnfreshPlansAreDiscardedAndRecomputedNotReused() {
        for (PlanStatus status : new PlanStatus[]{PlanStatus.STALE, PlanStatus.CANCELLED}) {
            ReplanTrigger.Trigger t = gate.evaluate(status, true, false, true);
            assertFalse(t.executable()); assertTrue(t.discardOld()); assertTrue(t.replan()); assertFalse(t.shortageProof());
        }
        ReplanTrigger.Trigger unfresh = gate.evaluate(PlanStatus.READY, true, false, false);
        assertEquals(ReplanTrigger.Kind.DISCARD_STALE, unfresh.kind()); assertEquals("RTS-EXEC-018", unfresh.code()); assertTrue(unfresh.discardOld());
    }
    @Test void budgetExhaustionDoesNotReportMaterialShortage() {
        ReplanTrigger.Trigger budget = gate.evaluate(PlanStatus.BUDGET_EXHAUSTED, true, false, true);
        assertFalse(budget.executable()); assertFalse(budget.shortageProof()); assertTrue(budget.discardOld()); assertEquals(ReplanTrigger.Kind.BUDGET_EXHAUSTED, budget.kind());
    }
    @Test void onlyNoSolutionProducesProofAndWaitingSelectionDoesNotExecute() {
        ReplanTrigger.Trigger none = gate.evaluate(PlanStatus.NO_SOLUTION, true, false, true);
        assertFalse(none.executable()); assertTrue(none.shortageProof()); assertTrue(none.replan());
        ReplanTrigger.Trigger wait = gate.evaluate(PlanStatus.WAITING_FOR_SELECTION, true, false, true);
        assertFalse(wait.executable()); assertEquals(ReplanTrigger.Kind.WAIT_SELECTION, wait.kind()); assertFalse(wait.shortageProof());
        ReplanTrigger.Trigger unsupported = gate.evaluate(PlanStatus.UNSUPPORTED, true, false, true);
        assertFalse(unsupported.executable()); assertFalse(unsupported.shortageProof());
    }
    @Test void frozenRetryBoundariesAreEightTenTwelveAndNeverNegative() {
        assertEquals(8, ReplanTrigger.LOCAL_TOP_UPS); assertEquals(10, ReplanTrigger.ORDER_REPLANS); assertEquals(12, ReplanTrigger.MATERIAL_REPLANS);
        assertTrue(gate.withinLimit(9, ReplanTrigger.Kind.NO_SOLUTION)); assertFalse(gate.withinLimit(12, ReplanTrigger.Kind.NO_SOLUTION));
        assertTrue(gate.withinLimit(9, ReplanTrigger.Kind.REPLAN)); assertFalse(gate.withinLimit(10, ReplanTrigger.Kind.REPLAN)); assertFalse(gate.withinLimit(-1, ReplanTrigger.Kind.REPLAN));
    }
}
