package com.gtnhrts.rts.test.core.task;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.test.core.task.testkit.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TaskGroupOrderTest {

    private static final class Tree {
        final TaskFixtures.Harness h = TaskFixtures.harness();
        final TaskId a;
        final TaskId b;
        final TaskId a1;
        final TaskId a2;
        final TaskId a1x;

        Tree() {
            h.ticker.set(1);
            a = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
            b = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
            a1 = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(a).orElseThrow())).taskId();
            a2 = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, h.service.find(a).orElseThrow())).taskId();
            a1x = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(a1).orElseThrow())).taskId();
        }
    }

    @Test
    void groupedCreationMaintainsOrderChildrenAndRevisions() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        assertEquals(new TaskGroup(null, List.of(), 0L), h.service.rootGroup());
        h.ticker.set(2);
        TaskId a = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskId b = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskId a1 = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(a).orElseThrow())).taskId();
        TaskId a2 = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, h.service.find(a).orElseThrow())).taskId();
        TaskId a1x = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(a1).orElseThrow())).taskId();

        assertEquals(new TaskGroup(null, List.of(a, b), 2L), h.service.rootGroup());
        assertEquals(new TaskGroup(a, List.of(a1, a2), 2L), h.service.group(a));
        assertEquals(new TaskGroup(a1, List.of(a1x), 1L), h.service.group(a1));
        assertEquals(new TaskGroup(b, List.of(), 0L), h.service.group(b));
        TaskView av = h.service.find(a).orElseThrow();
        assertEquals(List.of(a1, a2), av.children());
        assertEquals(3L, av.revision());
        assertEquals(TaskState.DRAFT, av.state());
        assertEquals(2L, h.service.find(a1).orElseThrow().revision());
        assertEquals(List.of(a1x), h.service.find(a1).orElseThrow().children());
        assertEquals(2L, h.service.runtime().facts(a).updatedAtTick());
        assertEquals(a, h.store.storedDoc.tasks().stream().filter(t -> t.id().equals(a)).findFirst().orElseThrow().id());
        assertEquals(List.of(a, a1, a1x, a2, b), h.service.list(TaskFilter.all()).stream().map(TaskView::id).toList());
    }

    @Test
    void listUsesRootFirstPreorderAndAllFiltersAreImmutableSnapshots() {
        Tree t = new Tree();
        TaskFixtures.Harness h = t.h;
        assertEquals(List.of(t.a, t.a1, t.a1x, t.a2, t.b),
                h.service.list(TaskFilter.all()).stream().map(TaskView::id).toList());
        TaskOutcome ready = h.service.apply(t.a1, TaskAction.START, 2L);
        assertTrue(ready.accepted());
        assertEquals(List.of(t.a1), h.service.list(new TaskFilter(Set.of(TaskState.READY), null, null, false))
                .stream().map(TaskView::id).toList());
        assertEquals(List.of(t.a1, t.a1x), h.service.list(new TaskFilter(Set.of(), TaskFixtures.KIND_B, null, false))
                .stream().map(TaskView::id).toList());
        assertEquals(List.of(t.a1, t.a2), h.service.list(new TaskFilter(Set.of(), null, t.a, false))
                .stream().map(TaskView::id).toList());
        assertEquals(List.of(t.a, t.b), h.service.list(new TaskFilter(Set.of(), null, null, true))
                .stream().map(TaskView::id).toList());
        assertEquals(List.of(t.a2), h.service.list(new TaskFilter(Set.of(TaskState.DRAFT), TaskFixtures.KIND_A, t.a, false))
                .stream().map(TaskView::id).toList());
        List<TaskView> snapshot = h.service.list(TaskFilter.all());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(snapshot.get(0)));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.get(0).children().add(t.b));
        assertThrows(IllegalArgumentException.class,
                () -> new TaskFilter(Set.of(), null, t.a, true));
        assertThrows(NullPointerException.class, () -> h.service.list(null));
        assertThrows(NullPointerException.class, () -> h.service.find(null));
        assertThrows(NullPointerException.class, () -> h.service.group(null));
        TaskId unknown = new SequenceTaskIds(777).next();
        assertTrue(h.service.find(unknown).isEmpty());
        assertEquals(new TaskGroup(unknown, List.of(), 0L), h.service.group(unknown));
    }

    @Test
    void reorderValidatesMembershipAndCasThenPersistsNewOrder() {
        Tree t = new Tree();
        TaskFixtures.Harness h = t.h;
        assertEquals(2L, h.service.rootGroup().revision());
        int saves = h.store.saveCalls;
        TaskOutcome missing = h.service.reorder(null, List.of(t.a), 2L);
        assertFailedOrder(missing, null, TaskState.DRAFT, "RTS-CORE-005", 2L);
        assertEquals(saves, h.store.saveCalls);
        assertFailedOrder(h.service.reorder(null, List.of(t.a, t.a, t.b), 2L), null,
                TaskState.DRAFT, "RTS-CORE-005", 2L);
        assertFailedOrder(h.service.reorder(null, List.of(t.a, t.a1), 2L), null,
                TaskState.DRAFT, "RTS-CORE-005", 2L);
        assertFailedOrder(h.service.reorder(null, Arrays.asList(t.a, null), 2L), null,
                TaskState.DRAFT, "RTS-CORE-005", 2L);
        assertFailedOrder(h.service.reorder(null, List.of(t.a, t.b), 1L), null,
                TaskState.DRAFT, "RTS-CORE-004", 2L);
        assertEquals(1L, h.sink.count("RTS-CORE-004"));
        assertEquals(saves, h.store.saveCalls);
        TaskId unknownGroup = new SequenceTaskIds(888).next();
        TaskOutcome unknown = h.service.reorder(unknownGroup, List.of(), 0L);
        assertEquals("RTS-CORE-002", unknown.failure().code());
        assertEquals(unknownGroup, unknown.taskId());
        assertEquals(0L, unknown.revision());
        assertThrows(NullPointerException.class, () -> h.service.reorder(null, null, 0L));

        // Same order is an idempotent accepted no-op with no write or revision increment.
        TaskOutcome noop = h.service.reorder(null, List.of(t.a, t.b), 2L);
        assertTrue(noop.accepted());
        assertNull(noop.taskId());
        assertEquals(TaskAction.REORDER, noop.action());
        assertEquals(TaskState.DRAFT, noop.state());
        assertEquals(2L, noop.revision());
        assertEquals(saves, h.store.saveCalls);

        h.ticker.set(8);
        long aRevisionBefore = h.service.find(t.a).orElseThrow().revision();
        TaskOutcome swapped = h.service.reorder(null, List.of(t.b, t.a), 2L);
        assertTrue(swapped.accepted());
        assertNull(swapped.taskId());
        assertEquals(TaskState.DRAFT, swapped.state());
        assertEquals(TaskAction.REORDER, swapped.action());
        assertEquals(3L, swapped.revision());
        assertEquals(List.of(t.b, t.a), h.service.rootGroup().orderedChildren());
        assertEquals(saves + 1, h.store.saveCalls);
        assertEquals(aRevisionBefore, h.service.find(t.a).orElseThrow().revision());
        assertEquals(List.of(t.b, t.a, t.a1, t.a1x, t.a2),
                h.service.list(TaskFilter.all()).stream().map(TaskView::id).toList());
    }

    @Test
    void nonRootReorderChangesGroupAndParentRevisionAndReportsParentState() {
        Tree t = new Tree();
        TaskFixtures.Harness h = t.h;
        h.ticker.set(4);
        long parentBefore = h.service.find(t.a).orElseThrow().revision();
        int saves = h.store.saveCalls;
        assertFailedOrder(h.service.reorder(t.a, List.of(t.a1, t.b), 2L), t.a,
                TaskState.DRAFT, "RTS-CORE-005", 2L);
        assertFailedOrder(h.service.reorder(t.a, List.of(t.a1, t.a2), 0L), t.a,
                TaskState.DRAFT, "RTS-CORE-004", 2L);
        assertEquals(saves, h.store.saveCalls);

        TaskOutcome same = h.service.reorder(t.a, List.of(t.a1, t.a2), 2L);
        assertTrue(same.accepted());
        assertEquals(t.a, same.taskId());
        assertEquals(TaskState.DRAFT, same.state());
        assertEquals(2L, same.revision());
        assertEquals(saves, h.store.saveCalls);

        TaskOutcome moved = h.service.reorder(t.a, List.of(t.a2, t.a1), 2L);
        assertTrue(moved.accepted());
        assertEquals(t.a, moved.taskId());
        assertEquals(TaskState.DRAFT, moved.state());
        assertEquals(3L, moved.revision());
        assertEquals(List.of(t.a2, t.a1), h.service.group(t.a).orderedChildren());
        assertEquals(List.of(t.a2, t.a1), h.service.find(t.a).orElseThrow().children());
        assertEquals(parentBefore + 1L, h.service.find(t.a).orElseThrow().revision());
        assertEquals(saves + 1, h.store.saveCalls);
        assertEquals(4L, h.service.runtime().facts(t.a).updatedAtTick());
        assertEquals(List.of(t.a, t.a2, t.a1, t.a1x, t.b),
                h.service.list(TaskFilter.all()).stream().map(TaskView::id).toList());
        // Child records themselves are untouched by reordering.
        assertEquals(1L, h.service.find(t.a2).orElseThrow().revision());
        assertEquals(2L, h.service.find(t.a1).orElseThrow().revision());
    }

    private static void assertFailedOrder(TaskOutcome outcome, TaskId taskId, TaskState state,
            String code, long revision) {
        assertFalse(outcome.accepted());
        assertEquals(TaskAction.REORDER, outcome.action());
        assertEquals(taskId, outcome.taskId());
        assertEquals(state, outcome.state());
        assertEquals(revision, outcome.revision());
        assertEquals(code, outcome.failure().code());
    }
}
