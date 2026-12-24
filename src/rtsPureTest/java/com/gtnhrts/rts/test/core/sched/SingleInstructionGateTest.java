package com.gtnhrts.rts.test.core.sched;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.core.sched.*;
import org.junit.jupiter.api.Test;

final class SingleInstructionGateTest {
    @Test
    void acceptedRequestSetsActiveAndSameTaskSecondRequestRejects006() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        h.driver.requestOnTick();
        SchedulerTickResult result = h.tick(1L, 0L);
        assertEquals(1, result.admitted().size());
        InstructionId firstId = result.admitted().get(0);
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(firstId, view.activeInstruction());
        assertEquals(TaskState.RUNNING, view.state());
        assertTrue(h.executor.isBusy());
        Instruction second = h.instruction(id);
        AdmissionResult again = h.scheduler.gate().request(id, view.revision(), second, 1L);
        assertFalse(again.accepted());
        assertEquals("RTS-CORE-006", again.code());
        assertTrue(h.scheduler.gate().codesThisTick().contains("RTS-CORE-006"));
        assertTrue(h.executor.isBusy());
        assertEquals(firstId, h.executor.inFlight().orElseThrow().id());
    }

    @Test
    void nonAutoAndMissingLeaseReject011BeforePrecheck() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        assertTrue(h.runtime.markRunning(id, h.service.find(id).orElseThrow().revision()));
        h.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 1L);
        h.scheduler.gate().beginTick(1L, 0L);
        TaskView view = h.service.find(id).orElseThrow();
        AdmissionResult noAuto = h.scheduler.gate().request(id, view.revision(), h.instruction(id), 1L);
        assertFalse(noAuto.accepted());
        assertEquals("RTS-CORE-011", noAuto.code());

        SchedulerTickTest.Harness auto = new SchedulerTickTest.Harness();
        TaskId autoId = auto.createReady();
        assertTrue(auto.runtime.markRunning(autoId, auto.service.find(autoId).orElseThrow().revision()));
        auto.scheduler.gate().beginTick(1L, 0L);
        TaskView autoView = auto.service.find(autoId).orElseThrow();
        AdmissionResult noLease = auto.scheduler.gate().request(autoId, autoView.revision(),
                auto.instruction(autoId), 1L);
        assertFalse(noLease.accepted());
        assertEquals("RTS-CORE-011", noLease.code());
        assertNull(auto.control.currentLease());
        assertFalse(auto.executor.isBusy());
    }

    @Test
    void missingHandlerRejects017AndDoesNotMarkRequestedOrAdmitted() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        assertTrue(h.runtime.markRunning(id, h.service.find(id).orElseThrow().revision()));
        assertNotNull(h.control.acquireAuto(id, 1L));
        h.scheduler.gate().beginTick(1L, 0L);
        TaskView view = h.service.find(id).orElseThrow();
        Instruction unknown = new Instruction(InstructionId.of(
                java.util.UUID.fromString("00000000-0000-0000-0000-000000000777")),
                id, "rts.test.no_handler", java.util.Map.of(), InstructionPolicy.query(5));
        AdmissionResult rejected = h.scheduler.gate().request(id, view.revision(), unknown, 1L);
        assertFalse(rejected.accepted());
        assertEquals("RTS-CORE-017", rejected.code());
        assertTrue(h.scheduler.gate().codesThisTick().contains("RTS-CORE-017"));
        assertFalse(h.executor.isBusy());
        assertTrue(h.scheduler.gate().admittedIdsThisTick().isEmpty());
        // Not marked as requested: a valid request for the same task/tick still passes admission.
        AdmissionResult valid = h.scheduler.gate().request(id, view.revision(), h.instruction(id), 1L);
        assertTrue(valid.accepted());
        assertTrue(h.executor.isBusy());
    }
}
