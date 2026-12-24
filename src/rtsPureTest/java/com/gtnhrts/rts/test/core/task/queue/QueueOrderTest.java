package com.gtnhrts.rts.test.core.task.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.core.task.group.TaskGroupDeniedException;
import com.gtnhrts.rts.core.task.queue.*;
import com.gtnhrts.rts.test.core.task.group.TaskGroupRestoreTest.Fixtures;
import java.util.*;
import org.junit.jupiter.api.Test;

final class QueueOrderTest {
    @Test
    void snapshotPreservesOrderIncludingTerminalTasksAndReadsPositions() {
        TaskView a = Fixtures.task(1, TaskState.COMPLETED, null);
        TaskView b = Fixtures.task(2, TaskState.READY, null);
        TaskView c = Fixtures.task(3, TaskState.CANCELLED, null);
        TaskGroup group = new TaskGroup(null, List.of(a.id(), b.id(), c.id()), 3L);
        Map<TaskId, TaskView> views = new LinkedHashMap<>();
        views.put(a.id(), a); views.put(b.id(), b); views.put(c.id(), c);
        Map<TaskId, TaskView> before = Map.copyOf(views);
        QueueSnapshot snapshot = QueueOrder.snapshot(group, views);
        assertEquals(List.of(a, b, c), snapshot.members());
        assertSame(a, snapshot.members().get(0));
        assertEquals(List.of(a.id(), b.id(), c.id()), snapshot.orderedIds());
        assertEquals(List.of(a.id(), b.id(), c.id()), QueueOrder.orderedIds(snapshot));
        assertEquals(0, snapshot.position(a.id()));
        assertEquals(1, QueueOrder.position(snapshot, b.id()));
        assertEquals(-1, snapshot.position(Fixtures.id(99)));
        assertEquals(Optional.of(a), snapshot.head());
        assertEquals(Optional.of(a), QueueOrder.head(snapshot));
        assertEquals(Optional.of(b), snapshot.next(a.id()));
        assertEquals(Optional.of(c), QueueOrder.next(snapshot, b.id()));
        assertTrue(snapshot.next(c.id()).isEmpty());
        assertTrue(snapshot.next(Fixtures.id(99)).isEmpty());
        assertEquals(TaskState.COMPLETED, snapshot.members().get(0).state());
        assertEquals(before, views);
        assertThrows(UnsupportedOperationException.class, () -> snapshot.members().add(b));
    }
    @Test
    void emptyQueueHasNoHeadAndMissingMemberViewRejects002() {
        QueueSnapshot empty = QueueOrder.snapshot(new TaskGroup(null, List.of(), 0L), Map.of());
        assertTrue(empty.head().isEmpty());
        assertEquals(-1, empty.position(Fixtures.id(1)));
        assertTrue(empty.next(Fixtures.id(1)).isEmpty());
        TaskId missing = Fixtures.id(77);
        TaskGroup group = new TaskGroup(Fixtures.id(5), List.of(missing), 1L);
        TaskGroupDeniedException denied = assertThrows(TaskGroupDeniedException.class,
                () -> QueueOrder.snapshot(group, Map.of()));
        assertEquals("RTS-CORE-002", denied.code());
        assertEquals("rts.core.taskgroup.deny.002", denied.messageKey());
        assertEquals(Map.of("taskId", missing.canonical()), denied.args());
    }
}
