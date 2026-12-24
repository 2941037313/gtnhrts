package com.gtnhrts.rts.test.core.sched;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.core.sched.*;
import com.gtnhrts.rts.test.core.task.testkit.TaskFixtures;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SchedulerPauseYieldTest {
    @Test
    void pauseCancelsInFlightConfirmedKeepsPausedAndCallsOnPauseOnce() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        h.driver.requestOnTick();
        SchedulerTickResult one = h.tick(1L, 0L);
        assertEquals(1, one.admitted().size());
        h.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        SchedulerTickResult two = h.tick(2L, 0L);
        assertTrue(two.admitted().isEmpty());
        assertTrue(two.serviced().isEmpty());
        assertEquals(1, two.delivered().size());
        assertEquals(InstructionStatus.CANCELLED, two.delivered().get(0).status());
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(TaskState.PAUSED, view.state());
        assertNull(view.failure());
        assertNull(view.activeInstruction());
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("pause")).count());
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("tick")).count());
        assertEquals("result:CANCELLED", h.driver.events.get(h.driver.events.size() - 1));
        // Repeated observation of PAUSED performs no new transition or onPause callback.
        SchedulerTickResult three = h.tick(3L, 0L);
        assertTrue(three.serviced().isEmpty());
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("pause")).count());
        assertEquals(1, h.control.currentLease() == null ? 1 : 0);
    }

    @Test
    void emergencyStopPausesAllPausableTasksAndCancelsInFlight() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId running = h.createReady();
        TaskId ready = h.createReady();
        h.driver.requestOnTick();
        assertEquals(1, h.tick(1L, 0L).admitted().size());
        h.control.requestEmergencyStop(2L);
        SchedulerTickResult result = h.tick(2L, 0L);
        assertEquals(ControlOwner.STOPPED, h.control.owner());
        assertEquals(TaskState.PAUSED, h.service.find(running).orElseThrow().state());
        assertEquals(TaskState.PAUSED, h.service.find(ready).orElseThrow().state());
        assertEquals(2, h.driver.events.stream().filter(e -> e.equals("pause")).count());
        assertEquals(1, result.delivered().size());
        assertEquals(InstructionStatus.CANCELLED, result.delivered().get(0).status());
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        assertEquals(2, h.driver.events.stream().filter(e -> e.equals("pause")).count());
    }

    @Test
    void playerYieldCancelsWhenAllowedWithoutPausingThenAutoAfterPlayerRunsAgain() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        h.driver.requestOnTick();
        assertEquals(1, h.tick(1L, 0L).admitted().size());
        h.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
        SchedulerTickResult yielded = h.tick(2L, 0L);
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(1, yielded.delivered().size());
        assertEquals(InstructionStatus.CANCELLED, yielded.delivered().get(0).status());
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(TaskState.RUNNING, view.state());
        assertNull(view.activeInstruction());
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        assertEquals(List.of("start", "tick", "result:CANCELLED"), h.driver.events);
        h.control.requestAutoAfterPlayer(3L);
        SchedulerTickResult resumed = h.tick(3L, 0L);
        assertEquals(List.of(id), resumed.serviced());
        assertEquals(1, resumed.admitted().size());
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertEquals(id, h.control.currentLease().taskId());
        assertEquals(TaskState.RUNNING, h.service.find(id).orElseThrow().state());
    }

    @Test
    void yieldWithCancelOnYieldFalseDoesNotRequestCancelAndLeavesInstructionInFlight() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        h.cancelOnYield = false;
        TaskId id = h.createReady();
        h.driver.requestOnTick();
        assertEquals(1, h.tick(1L, 0L).admitted().size());
        h.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
        SchedulerTickResult yielded = h.tick(2L, 0L);
        assertTrue(yielded.delivered().isEmpty());
        assertTrue(h.executor.isBusy());
        assertFalse(h.executor.inFlight().orElseThrow().cancelRequested());
        assertEquals(List.of("start", "tick"), h.driver.events);
        assertNull(h.control.currentLease());
        assertEquals(TaskState.RUNNING, h.service.find(id).orElseThrow().state());
        assertNotNull(h.service.find(id).orElseThrow().activeInstruction());
    }

    @Test
    void onStartOnceBeforeTickAndExternalResumeCallsOnResumeOnce() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        SchedulerTickResult first = h.tick(1L, 0L);
        assertEquals(List.of(id), first.serviced());
        assertEquals(List.of("start", "tick"), h.driver.events);
        h.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        h.tick(2L, 0L);
        assertEquals(TaskState.PAUSED, h.service.find(id).orElseThrow().state());
        assertEquals(List.of("start", "tick", "pause"), h.driver.events);
        long rev = h.service.find(id).orElseThrow().revision();
        assertTrue(h.service.apply(id, TaskAction.RESUME, rev).accepted());
        h.control.requestResume(3L);
        SchedulerTickResult resumed = h.tick(3L, 0L);
        assertEquals(List.of(id), resumed.serviced());
        assertEquals(TaskState.RUNNING, h.service.find(id).orElseThrow().state());
        assertEquals(List.of("start", "tick", "pause", "resume", "tick"), h.driver.events);
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("start")).count());
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("resume")).count());
        assertEquals(2, h.driver.events.stream().filter(e -> e.equals("tick")).count());
    }

    @Test
    void onStartFailureIsIsolatedOnceAndDoesNotTick() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        h.driver.onStartAction = c -> { throw new IllegalStateException("start boom"); };
        SchedulerTickResult result = h.tick(1L, 0L);
        assertTrue(result.codes().contains("RTS-CORE-012"));
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-012", view.failure().code());
        assertEquals(List.of("start"), h.driver.events);
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        SchedulerTickResult second = h.tick(2L, 0L);
        assertEquals(List.of("start"), h.driver.events);
        assertTrue(second.codes().isEmpty());
    }

    @Test
    void externalCancelAndCascadeCallOnCancelOnceInTurnOrder() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId parent = h.createReady();
        TaskId child = h.service.create(TaskFixtures.childSpec(SchedulerTickTest.KIND,
                h.service.find(parent).orElseThrow())).taskId();
        assertTrue(h.service.apply(child, TaskAction.START, 1L).accepted());
        h.tick(1L, 0L);
        assertEquals(List.of("start", "tick"), h.driver.events);
        long rev = h.service.find(parent).orElseThrow().revision();
        assertTrue(h.service.apply(parent, TaskAction.CANCEL, rev).accepted());
        assertEquals(TaskState.CANCELLED, h.service.find(parent).orElseThrow().state());
        assertEquals(TaskState.CANCELLED, h.service.find(child).orElseThrow().state());
        h.tick(2L, 0L);
        assertEquals(List.of("start", "tick", "cancel", "cancel"), h.driver.events);
        h.tick(3L, 0L);
        assertEquals(2, h.driver.events.stream().filter(e -> e.equals("cancel")).count());
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("start")).count());
    }

    @Test
    void draftCancelledBeforeFirstObservationGetsOnCancelWithoutOnStart() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createRoot();
        assertTrue(h.service.apply(id, TaskAction.CANCEL, 1L).accepted());
        h.tick(1L, 0L);
        assertEquals(List.of("cancel"), h.driver.events);
        h.tick(2L, 0L);
        assertEquals(1, h.driver.events.stream().filter(e -> e.equals("cancel")).count());
        assertEquals(0, h.driver.events.stream().filter(e -> e.equals("start")).count());
    }

    @Test
    void onCancelFailureIsIsolatedOnceAndNeverRetried() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        h.tick(1L, 0L);
        h.driver.onCancelAction = c -> { throw new IllegalStateException("cancel boom"); };
        long rev = h.service.find(id).orElseThrow().revision();
        assertTrue(h.service.apply(id, TaskAction.CANCEL, rev).accepted());
        SchedulerTickResult result = h.tick(2L, 0L);
        assertTrue(result.codes().contains("RTS-CORE-012"));
        assertEquals(TaskState.CANCELLED, h.service.find(id).orElseThrow().state());
        assertEquals(List.of("start", "tick", "cancel"), h.driver.events);
        SchedulerTickResult third = h.tick(3L, 0L);
        assertEquals(List.of("start", "tick", "cancel"), h.driver.events);
        assertTrue(third.codes().isEmpty());
    }

    @Test
    void onResumeFailureIsIsolatedOnceMarksAttentionAndDoesNotTick() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId id = h.createReady();
        h.tick(1L, 0L);
        h.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        h.tick(2L, 0L);
        long rev = h.service.find(id).orElseThrow().revision();
        assertTrue(h.service.apply(id, TaskAction.RESUME, rev).accepted());
        h.control.requestResume(3L);
        h.driver.onResumeAction = c -> { throw new IllegalStateException("resume boom"); };
        SchedulerTickResult result = h.tick(3L, 0L);
        assertTrue(result.codes().contains("RTS-CORE-012"));
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-012", view.failure().code());
        assertEquals(List.of("start", "tick", "pause", "resume"), h.driver.events);
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        SchedulerTickResult fourth = h.tick(4L, 0L);
        assertEquals(List.of("start", "tick", "pause", "resume"), h.driver.events);
        assertTrue(fourth.codes().isEmpty());
    }
}
