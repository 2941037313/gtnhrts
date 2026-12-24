package com.gtnhrts.rts.test.core.task.group;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.core.task.group.*;
import com.gtnhrts.rts.test.core.task.group.TaskGroupRestoreTest.Fixtures;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TaskGroupAggregationTest {
    @Test
    void parentChildAttachAndCompleteGuardsUseExistingCodes() {
        TaskView parent = Fixtures.task(1, TaskState.RUNNING, null);
        TaskView child = Fixtures.task(2, TaskState.READY, parent.id());
        assertTrue(ParentChildRules.checkAttach(child.id(), parent).isEmpty());
        assertEquals("RTS-CORE-002", ParentChildRules.checkAttach(child.id(), null).orElseThrow().code());
        assertEquals("RTS-CORE-005", ParentChildRules.checkAttach(parent.id(), parent).orElseThrow().code());
        TaskView terminalParent = Fixtures.task(1, TaskState.COMPLETED, null);
        assertEquals("RTS-CORE-005", ParentChildRules.checkAttach(child.id(), terminalParent).orElseThrow().code());
        TaskFailure inFlight = ParentChildRules.checkComplete(parent, List.of(child), true).orElseThrow();
        assertEquals("RTS-CORE-008", inFlight.code());
        assertEquals("rts.core.taskgroup.deny.008", inFlight.messageKey());
        TaskFailure waitingChild = ParentChildRules.checkComplete(parent, List.of(child), false).orElseThrow();
        assertEquals("RTS-CORE-005", waitingChild.code());
        TaskView done = Fixtures.task(2, TaskState.COMPLETED, parent.id());
        assertTrue(ParentChildRules.checkComplete(parent, List.of(done), false).isEmpty());
        assertTrue(ParentChildRules.checkComplete(parent, List.of(), false).isEmpty());
        assertEquals(TaskState.RUNNING, parent.state());
    }

    @Test
    void aggregateCountsProgressUnknownTotalsAndEmptyGroupsWithoutMutatingParent() {
        TaskView a = Fixtures.task(1, TaskState.COMPLETED, null, 5, 10);
        TaskView b = Fixtures.task(2, TaskState.FAILED, null, 1, 3);
        TaskView c = Fixtures.task(3, TaskState.RUNNING, null, 2, -1);
        TaskGroup group = new TaskGroup(null, List.of(a.id(), b.id(), c.id()), 3L);
        Map<TaskId, TaskView> views = new LinkedHashMap<>();
        views.put(a.id(), a); views.put(b.id(), b); views.put(c.id(), c);
        TaskGroupSummary summary = TaskGroupSummary.aggregate(group, views);
        assertNull(summary.parentId());
        assertEquals(3L, summary.groupRevision());
        assertEquals(List.of(a.id(), b.id(), c.id()), summary.orderedChildren());
        assertEquals(1, summary.completed());
        assertEquals(1, summary.failed());
        assertEquals(0, summary.cancelled());
        assertEquals(1, summary.active());
        assertEquals(8, summary.done());
        assertEquals(-1, summary.total());
        assertTrue(summary.hasNonTerminal());
        assertEquals(new TaskProgress(2, -1, ""), c.progress());
        TaskGroup allTerminal = new TaskGroup(Fixtures.id(9), List.of(a.id(), b.id()), 1L);
        TaskGroupSummary terminalSummary = TaskGroupSummary.aggregate(allTerminal, views);
        assertEquals(13, terminalSummary.total());
        assertEquals(6, terminalSummary.done());
        assertFalse(terminalSummary.hasNonTerminal());
        TaskGroupSummary empty = TaskGroupSummary.aggregate(new TaskGroup(Fixtures.id(10), List.of(), 0L), views);
        assertEquals(0, empty.done());
        assertEquals(0, empty.total());
        assertEquals(0, empty.active());
        assertFalse(empty.hasNonTerminal());
        TaskGroupDeniedException missing = assertThrows(TaskGroupDeniedException.class,
                () -> TaskGroupSummary.aggregate(new TaskGroup(Fixtures.id(11), List.of(a.id(), Fixtures.id(88)), 0L), views));
        assertEquals("RTS-CORE-002", missing.code());
        assertEquals(a, views.get(a.id()));
    }
}
