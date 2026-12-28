package com.gtnhrts.rts.test.autocore.production.lp;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.LpOrderState;
import com.gtnhrts.rts.autocore.production.lp.*;
import org.junit.jupiter.api.Test;

final class LpRestartTest {
    private final LpRestartPlanner planner = new LpRestartPlanner();
    private LpRestartPlanner.RestartPlan plan(com.gtnhrts.rts.api.plan.LpOrder order, LpOrderFile file, boolean env, boolean table) {
        return planner.plan(order, file, true, true, true, table, env, true);
    }
    @Test void matchingFileRecoversAwaitingAndPartialWithSameOrderTableAndRemaining() {
        com.gtnhrts.rts.api.plan.LpOrder awaiting = new com.gtnhrts.rts.api.plan.LpOrder(
                "lp_a", "w", "p", "i:1:x:0:0:", 9, new com.gtnhrts.rts.api.blueprint.GridPos(1, 2, 3), LpOrderState.AWAITING, 10, 30, "f.order");
        LpOrderFile file = LpOrderFile.from(awaiting);
        LpRestartPlanner.RestartPlan plan = plan(awaiting, file, true, true);
        assertTrue(plan.recoverable()); assertEquals(LpOrderState.AWAITING, plan.order().state()); assertEquals(9, plan.order().remaining()); assertEquals("lp_a", plan.order().orderId());
        assertFalse(plan.resubmit()); assertFalse(plan.newOrder()); assertFalse(plan.deleteFile());
        com.gtnhrts.rts.api.plan.LpOrder partial = new com.gtnhrts.rts.api.plan.LpOrder(
                "lp_b", "w", "p", "i:1:x:0:0:", 4, new com.gtnhrts.rts.api.blueprint.GridPos(1, 2, 3), LpOrderState.PARTIAL, 10, 30, "f2.order");
        LpRestartPlanner.RestartPlan restored = plan(partial, LpOrderFile.from(partial), true, true);
        assertTrue(restored.recoverable()); assertEquals(LpOrderState.PARTIAL, restored.order().state()); assertEquals(4, restored.order().remaining());
    }
    @Test void missingCorruptOrMismatchedFileNeverGuessesOrCreatesNewOrder() {
        com.gtnhrts.rts.api.plan.LpOrder order = new com.gtnhrts.rts.api.plan.LpOrder(
                "lp_a", "w", "p", "i:1:x:0:0:", 9, new com.gtnhrts.rts.api.blueprint.GridPos(1, 2, 3), LpOrderState.AWAITING, 10, 30, "f.order");
        LpOrderFile file = LpOrderFile.from(order);
        for (LpRestartPlanner.RestartPlan plan : java.util.List.of(
                planner.plan(order, null, true, true, true, true, true, true),
                planner.plan(order, file, false, true, true, true, true, true),
                planner.plan(order, file, true, true, true, true, true, false))) {
            assertFalse(plan.recoverable()); assertEquals("RTS-EXEC-021", plan.code()); assertFalse(plan.resubmit()); assertFalse(plan.newOrder()); assertFalse(plan.deleteFile());
            assertEquals("lp_a", plan.order().orderId()); assertEquals(9, plan.order().remaining());
        }
        LpRestartPlanner.RestartPlan mismatch = planner.plan(order, new LpOrderFile("lp_other", "w", "p", file.itemKey(), 9, file.tablePos(), file.createdAtTick()), true, true, true, true, true, true);
        assertFalse(mismatch.recoverable()); assertEquals("RTS-EXEC-021", mismatch.code()); assertFalse(mismatch.newOrder());
    }
    @Test void environmentOrTableLossKeepsOriginalOrderWindowInterruptedAndNeverResends() {
        com.gtnhrts.rts.api.plan.LpOrder order = new com.gtnhrts.rts.api.plan.LpOrder(
                "lp_a", "w", "p", "i:1:x:0:0:", 9, new com.gtnhrts.rts.api.blueprint.GridPos(1, 2, 3), LpOrderState.AWAITING, 10, 30, "f.order");
        LpOrderFile file = LpOrderFile.from(order);
        LpRestartPlanner.RestartPlan noEnv = plan(order, file, false, true), noTable = plan(order, file, true, false);
        assertEquals(LpOrderState.WINDOW_INTERRUPTED, noEnv.order().state()); assertEquals(LpOrderState.WINDOW_INTERRUPTED, noTable.order().state());
        assertFalse(noEnv.recoverable()); assertFalse(noTable.recoverable()); assertEquals("RTS-EXEC-021", noEnv.code()); assertFalse(noEnv.resubmit()); assertFalse(noTable.deleteFile());
        assertEquals(9, noEnv.order().remaining()); assertEquals(order.createdAtTick(), noEnv.order().createdAtTick());
    }
    @Test void recordedWithoutSendEvidenceOrTerminalOrdersAreNeverAutoSubmittedAgain() {
        com.gtnhrts.rts.api.plan.LpOrder recorded = new com.gtnhrts.rts.api.plan.LpOrder(
                "lp_a", "w", "p", "i:1:x:0:0:", 9, new com.gtnhrts.rts.api.blueprint.GridPos(1, 2, 3), LpOrderState.RECORDED, 10, 10, "f.order");
        LpRestartPlanner.RestartPlan planned = plan(recorded, LpOrderFile.from(recorded), true, true);
        assertFalse(planned.recoverable()); assertEquals("RTS-EXEC-023", planned.code()); assertFalse(planned.newOrder()); assertFalse(planned.resubmit());
        for (LpOrderState terminal : java.util.List.of(LpOrderState.FULFILLED, LpOrderState.TIMEOUT, LpOrderState.STALE)) {
            com.gtnhrts.rts.api.plan.LpOrder order = new com.gtnhrts.rts.api.plan.LpOrder("lp_t", "w", "p", "i:1:x:0:0:", 0, recorded.tablePos(), terminal, 10, 20, "f.order");
            LpRestartPlanner.RestartPlan p = plan(order, LpOrderFile.from(order), true, true);
            assertFalse(p.recoverable()); assertEquals(terminal, p.order().state()); assertFalse(p.resubmit()); assertFalse(p.deleteFile());
        }
    }
}
