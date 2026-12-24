package com.gtnhrts.rts.test.core.sched;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.core.sched.*;
import com.gtnhrts.rts.test.core.task.testkit.TaskFixtures;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SchedulerFairnessTest {
    @Test
    void oneUnitBudgetRotatesActiveTurnAndDefersOtherRunningTask() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness(new SchedulerConfig(1, 0L));
        TaskId a = h.createReady();
        TaskId b = h.createReady();
        h.ticker.set(1L);
        assertTrue(h.runtime.markRunning(b, h.service.find(b).orElseThrow().revision()));
        SchedulerTickResult one = h.tick(1L, 0L);
        assertEquals(List.of(a), one.serviced());
        assertEquals(List.of(b), one.deferred());
        assertTrue(one.budgetExhausted());
        assertEquals(List.of("start", "tick"), h.driver.events);
        assertNull(h.control.currentLease());
        SchedulerTickResult two = h.tick(2L, 0L);
        assertEquals(List.of(b), two.serviced());
        assertEquals(List.of(a), two.deferred());
        assertTrue(two.budgetExhausted());
        SchedulerTickResult three = h.tick(3L, 0L);
        assertEquals(List.of(a), three.serviced());
        assertEquals(List.of(b), three.deferred());
        assertEquals(5, h.driver.events.size());
        assertEquals(TaskState.RUNNING, h.service.find(a).orElseThrow().state());
        assertEquals(TaskState.RUNNING, h.service.find(b).orElseThrow().state());
    }

    @Test
    void twoUnitsTickActiveThenOtherRunningAndDoNotDefer() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness(new SchedulerConfig(2, 0L));
        TaskId a = h.createReady();
        TaskId b = h.createReady();
        SchedulerTickResult one = h.tick(1L, 0L);
        assertEquals(List.of(a), one.serviced());
        assertTrue(one.deferred().isEmpty());
        assertFalse(one.budgetExhausted());
        SchedulerTickResult two = h.tick(2L, 0L);
        assertEquals(List.of(b, a), two.serviced());
        assertTrue(two.deferred().isEmpty());
        assertTrue(two.budgetExhausted());
        assertEquals(5, h.driver.events.size());
    }

    @Test
    void terminalImmediateAdmissionDoesNotStartNextTaskSameTickButRotatesNextTick() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId a = h.createReady();
        TaskId b = h.createReady();
        h.handler.beginTerminal = true;
        h.driver.requestOnTick();
        SchedulerTickResult one = h.tick(1L, 0L);
        assertEquals(List.of(a), one.serviced());
        assertEquals(1, one.admitted().size());
        assertEquals(1, one.delivered().size());
        assertEquals(InstructionStatus.COMPLETED, one.delivered().get(0).status());
        assertTrue(h.driver.admitted.stream().allMatch(id -> id.equals(one.admitted().get(0))));
        assertEquals(TaskState.READY, h.service.find(b).orElseThrow().state());
        SchedulerTickResult two = h.tick(2L, 0L);
        assertEquals(b, two.serviced().get(0));
        assertTrue(two.serviced().contains(a));
        assertEquals(1, two.admitted().size());
        assertNotEquals(one.admitted().get(0), two.admitted().get(0));
        assertEquals(List.of(a, b), h.scheduler.snapshot().serviceOrder());
        assertEquals(TaskState.RUNNING, h.service.find(a).orElseThrow().state());
        assertEquals(TaskState.RUNNING, h.service.find(b).orElseThrow().state());
    }

    @Test
    void turnOrderIsRootFirstPreorderUsingGroups() {
        SchedulerTickTest.Harness h = new SchedulerTickTest.Harness();
        TaskId a = h.createReady();
        TaskId b = h.createReady();
        TaskId child = h.service.create(TaskFixtures.childSpec(SchedulerTickTest.KIND,
                h.service.find(a).orElseThrow())).taskId();
        List<TaskId> order = TurnOrder.flatten(h.adapter, h.adapter.snapshots());
        assertEquals(List.of(a, child, b), order);
        assertThrows(UnsupportedOperationException.class, () -> order.add(a));
        assertEquals(List.of(a, b), h.adapter.rootGroup().orderedChildren());
        assertEquals(List.of(child), h.adapter.group(a).orderedChildren());
    }
}
