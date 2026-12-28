package com.gtnhrts.rts.test.autocore.production.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.autocore.production.diag.*;
import com.gtnhrts.rts.api.plan.*;
import java.util.List;
import org.junit.jupiter.api.Test;
final class ReplanReasonTest {
    @Test void budgetsEightLocalTenOrderTwelveMaterial() {
        assertTrue(ReplanReason.localTopUpAllowed(7)); assertFalse(ReplanReason.localTopUpAllowed(8));
        assertTrue(ReplanReason.orderReplanAllowed(9)); assertFalse(ReplanReason.orderReplanAllowed(10));
        assertTrue(ReplanReason.materialReplanAllowed(11)); assertFalse(ReplanReason.materialReplanAllowed(12));
    }
    @Test void reasonCarriesOldNewDeviationsReceiptsAndNextAction() {
        PlanDeviation d = new PlanDeviation("station-a", "station-b", "RTS-EXEC-005", 9L);
        ReplanReason r = new ReplanReason(ReplanReason.Trigger.STAGE_FAILED, 1, 2, "plan-1", "plan-2", true, false,
                List.of(d), "proof-1", List.of("receipt-1"), 2, 3, 4, "EXECUTE_NEW_PLAN", "RTS-EXEC-006");
        assertEquals(1, r.oldGeneration()); assertEquals(2, r.newGeneration());
        assertEquals("station-a", r.deviations().get(0).fromStation());
        assertEquals(List.of("receipt-1"), r.retainedReceiptIds());
        assertEquals("EXECUTE_NEW_PLAN", ReplanReason.nextAction(true, false, false));
        assertEquals("WAIT_PLAYER", ReplanReason.nextAction(true, true, false));
        assertTrue(r.withBudget(8, 10, 12).budgetExhausted(ReplanReason.Trigger.PROBABILITY_UNDERPRODUCTION));
        assertTrue(r.withBudget(8, 10, 12).budgetExhausted(ReplanReason.Trigger.MATERIAL_GAP));
        assertTrue(r.withBudget(8, 10, 12).budgetExhausted(ReplanReason.Trigger.STAGE_FAILED));
    }
    @Test void stageDiffKeepsConfirmedReceiptsAndRejectsOldOrEqualGeneration() {
        var old = new StageDiff.Snapshot("smelt", 2, List.of("r-old-1", "r-old-2"));
        var same = new StageDiff.Snapshot("smelt", 2, List.of("r-old-1"));
        var added = new StageDiff.Snapshot("craft", 1, List.of());
        StageDiff diff = StageDiff.compare(1, 2, List.of(old), List.of(same, added));
        assertTrue(diff.accepted()); assertEquals(2, diff.changes().size());
        assertEquals(StageDiff.Kind.RETAINED, diff.changes().get(0).kind());
        assertEquals(List.of("r-old-1", "r-old-2"), diff.changes().get(0).retainedReceiptIds());
        assertEquals(StageDiff.Kind.ADDED, diff.changes().get(1).kind());
        assertFalse(StageDiff.compare(2, 2, List.of(old), List.of(same)).accepted());
        assertFalse(StageDiff.accepts(1, 2)); assertTrue(StageDiff.accepts(2, 2));
    }
}
