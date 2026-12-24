package com.gtnhrts.rts.test.core.task.group;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.core.task.group.*;
import java.util.*;
import org.junit.jupiter.api.Test;

public final class TaskGroupRestoreTest {
    public static final class Fixtures {
        public static TaskId id(long n) { return TaskId.of(new UUID(0L, n)); }
        public static TaskView task(long n, TaskState state, TaskId parent, int done, int total) {
            TaskId id = id(n);
            TaskSpec spec = new TaskSpec(TaskKind.of("rts.test.group"), "rts.test.group", parent, Map.of());
            return new TaskView(id, spec, state, new TaskProgress(done, total, ""), 1L,
                    null, List.of(), null);
        }
        public static TaskView task(long n, TaskState state, TaskId parent) { return task(n, state, parent, 0, 0); }
    }

    @Test
    void validSnapshotRoundTripsOrderRevisionsAndSnapshotSorting() {
        TaskView t1 = Fixtures.task(1, TaskState.READY, null);
        TaskView t2 = Fixtures.task(2, TaskState.READY, null);
        TaskView c1 = Fixtures.task(11, TaskState.READY, t1.id());
        TaskView c2 = Fixtures.task(12, TaskState.READY, t2.id());
        TaskGroupEngine engine = new TaskGroupEngine();
        engine.register(t1, null);
        engine.register(t2, null);
        engine.register(c2, t2);
        engine.register(c1, t1);
        Map<TaskId, TaskView> views = new LinkedHashMap<>();
        for (TaskView v : List.of(t1, t2, c1, c2)) views.put(v.id(), v);
        TaskGroupSnapshot snapshot = engine.snapshot();
        assertEquals(t1.id(), snapshot.groups().get(1).parentId());
        assertEquals(t2.id(), snapshot.groups().get(2).parentId());
        TaskGroupEngine restored = TaskGroupEngine.restore(snapshot, views);
        assertEquals(engine.rootGroup(), restored.rootGroup());
        assertEquals(engine.group(t1.id()), restored.group(t1.id()));
        assertEquals(engine.group(t2.id()), restored.group(t2.id()));
        assertEquals(snapshot, restored.snapshot());
        assertEquals(snapshot, TaskGroupSnapshot.of(new ArrayList<>(List.of(
                engine.group(t2.id()), engine.rootGroup(), engine.group(t1.id())))));
    }
    @Test
    void missingParentMissingViewMismatchDuplicateAndCycleAllReject012WithoutPartialResult() {
        TaskView t1 = Fixtures.task(1, TaskState.READY, null);
        TaskGroup root = new TaskGroup(null, List.of(t1.id()), 1L);
        Map<TaskId, TaskView> onlyRoot = new LinkedHashMap<>();
        onlyRoot.put(t1.id(), t1);
        TaskView x = Fixtures.task(2, TaskState.READY, Fixtures.id(99));
        TaskGroup orphan = new TaskGroup(Fixtures.id(99), List.of(x.id()), 1L);
        TaskGroupSnapshot missingParent = TaskGroupSnapshot.of(List.of(root, orphan));
        Map<TaskId, TaskView> withOrphan = new LinkedHashMap<>(onlyRoot);
        withOrphan.put(x.id(), x);
        assertDenied(() -> TaskGroupEngine.restore(missingParent, withOrphan));
        TaskGroupSnapshot missingView = TaskGroupSnapshot.of(List.of(root));
        assertDenied(() -> TaskGroupEngine.restore(missingView, Map.of()));
        TaskView mismatched = Fixtures.task(1, TaskState.READY, Fixtures.id(2));
        assertDenied(() -> TaskGroupEngine.restore(TaskGroupSnapshot.of(List.of(root)), Map.of(t1.id(), mismatched)));
        TaskView child = Fixtures.task(2, TaskState.READY, t1.id());
        TaskGroupSnapshot duplicate = TaskGroupSnapshot.of(List.of(root, new TaskGroup(t1.id(), List.of(child.id(), child.id()), 1L)));
        Map<TaskId, TaskView> dupViews = new LinkedHashMap<>(onlyRoot);
        dupViews.put(child.id(), child);
        assertDenied(() -> TaskGroupEngine.restore(duplicate, dupViews));
        TaskView a = Fixtures.task(3, TaskState.READY, Fixtures.id(4));
        TaskView b = Fixtures.task(4, TaskState.READY, a.id());
        TaskGroupSnapshot cycle = TaskGroupSnapshot.of(List.of(new TaskGroup(null, List.of(), 0L),
                new TaskGroup(a.id(), List.of(b.id()), 1L), new TaskGroup(b.id(), List.of(a.id()), 1L)));
        Map<TaskId, TaskView> cycleViews = new LinkedHashMap<>();
        cycleViews.put(a.id(), a); cycleViews.put(b.id(), b);
        assertDenied(() -> TaskGroupEngine.restore(cycle, cycleViews));
    }
    private static void assertDenied(Runnable action) {
        TaskGroupDeniedException denied = assertThrows(TaskGroupDeniedException.class, action::run);
        assertEquals("RTS-CORE-012", denied.code());
        assertEquals("rts.core.taskgroup.deny.012", denied.messageKey());
        assertFalse(denied.retryable());
    }

    @Test
    void fifoRootAndChildGroupsAppendWithRevisionIncrement() {
        TaskGroupEngine engine = new TaskGroupEngine();
        TaskView t1 = Fixtures.task(1, TaskState.READY, null);
        TaskView t2 = Fixtures.task(2, TaskState.READY, null);
        TaskView t3 = Fixtures.task(3, TaskState.READY, null);
        TaskView c1 = Fixtures.task(11, TaskState.READY, t1.id());
        TaskView c2 = Fixtures.task(12, TaskState.READY, t1.id());
        TaskView t4 = Fixtures.task(4, TaskState.READY, null);
        engine.register(t1, null);
        engine.register(t2, null);
        engine.register(t3, null);
        engine.register(c1, t1);
        engine.register(c2, t1);
        engine.register(t4, null);
        assertEquals(new TaskGroup(null, List.of(t1.id(), t2.id(), t3.id(), t4.id()), 4L), engine.rootGroup());
        assertEquals(new TaskGroup(t1.id(), List.of(c1.id(), c2.id()), 2L), engine.group(t1.id()));
        assertEquals(new TaskGroup(Fixtures.id(99), List.of(), 0L), engine.group(Fixtures.id(99)));
        TaskGroupSnapshot snapshot = engine.snapshot();
        assertEquals(engine.rootGroup(), snapshot.root());
        assertEquals(Optional.of(engine.group(t1.id())), snapshot.find(t1.id()));
        assertTrue(snapshot.groups().get(0).parentId() == null);
        assertEquals(2, snapshot.groups().size());
        TaskGroupDeniedException duplicate = assertThrows(TaskGroupDeniedException.class,
                () -> engine.register(t1, null));
        assertEquals("RTS-CORE-005", duplicate.code());
        assertEquals("rts.core.taskgroup.deny.005", duplicate.messageKey());
        assertFalse(duplicate.retryable());
        assertEquals(new TaskGroup(null, List.of(t1.id(), t2.id(), t3.id(), t4.id()), 4L), engine.rootGroup());
        TaskGroupDeniedException unknownParent = assertThrows(TaskGroupDeniedException.class,
                () -> engine.register(Fixtures.task(20, TaskState.READY, Fixtures.id(99)), Fixtures.task(99, TaskState.READY, null)));
        assertEquals("RTS-CORE-002", unknownParent.code());
        TaskGroupDeniedException terminalParent = assertThrows(TaskGroupDeniedException.class,
                () -> engine.register(Fixtures.task(21, TaskState.READY, t2.id()), Fixtures.task(2, TaskState.COMPLETED, null)));
        assertEquals("RTS-CORE-005", terminalParent.code());
        assertTrue(engine.rootGroup().orderedChildren().contains(t2.id()));
    }

    @Test
    void reorderCasRejectsInvalidPermutationsAndSameOrderIsIdempotent() {
        TaskGroupEngine engine = new TaskGroupEngine();
        TaskView t1 = Fixtures.task(1, TaskState.READY, null);
        TaskView t2 = Fixtures.task(2, TaskState.READY, null);
        TaskView t3 = Fixtures.task(3, TaskState.READY, null);
        engine.register(t1, null);
        engine.register(t2, null);
        engine.register(t3, null);
        TaskGroup original = engine.rootGroup();
        assertEquals(3L, original.revision());
        TaskGroupDeniedException stale = assertThrows(TaskGroupDeniedException.class,
                () -> engine.reorder(null, List.of(t2.id(), t1.id(), t3.id()), 2L));
        assertEquals("RTS-CORE-004", stale.code());
        assertTrue(stale.retryable());
        assertEquals(original, engine.rootGroup());
        for (List<TaskId> invalid : List.of(
                List.of(t2.id(), t1.id()),
                List.of(t2.id(), t1.id(), t3.id(), t1.id()),
                List.of(t2.id(), t1.id(), t1.id()),
                Arrays.asList(t2.id(), null, t3.id()),
                List.of(t2.id(), t1.id(), Fixtures.id(99)))) {
            TaskGroupDeniedException bad = assertThrows(TaskGroupDeniedException.class,
                    () -> engine.reorder(null, invalid, 3L));
            assertEquals("RTS-CORE-005", bad.code());
            assertEquals(original, engine.rootGroup());
        }
        TaskGroup reordered = engine.reorder(null, List.of(t2.id(), t1.id(), t3.id()), 3L);
        assertEquals(List.of(t2.id(), t1.id(), t3.id()), reordered.orderedChildren());
        assertEquals(4L, reordered.revision());
        assertEquals(reordered, engine.rootGroup());
        TaskGroup same = engine.reorder(null, List.of(t2.id(), t1.id(), t3.id()), 4L);
        assertSame(reordered, same);
        assertEquals(4L, engine.rootGroup().revision());
        TaskGroupDeniedException missingGroup = assertThrows(TaskGroupDeniedException.class,
                () -> engine.reorder(t1.id(), List.of(), 0L));
        assertEquals("RTS-CORE-002", missingGroup.code());
        assertTrue(reordered.orderedChildren().stream().noneMatch(Objects::isNull));
    }

    @Test
    void cascadeCancelOrderSkipsTerminalDescendantsButStillVisitsTheirChildren() {
        TaskGroupEngine engine = new TaskGroupEngine();
        TaskView t1 = Fixtures.task(1, TaskState.RUNNING, null);
        TaskView t2 = Fixtures.task(2, TaskState.RUNNING, null);
        TaskView c1 = Fixtures.task(11, TaskState.COMPLETED, t1.id());
        TaskView c2 = Fixtures.task(12, TaskState.CANCELLED, t1.id());
        TaskView g1 = Fixtures.task(111, TaskState.READY, c1.id());
        engine.register(t1, null);
        engine.register(t2, null);
        engine.register(c1, t1);
        engine.register(c2, t1);
        engine.register(g1, Fixtures.task(11, TaskState.READY, t1.id()));
        Map<TaskId, TaskView> views = new LinkedHashMap<>();
        for (TaskView v : List.of(t1, t2, c1, c2, g1)) views.put(v.id(), v);
        Map<TaskId, TaskView> before = Map.copyOf(views);
        assertEquals(List.of(g1.id()), engine.cascadeCancelOrder(t1.id(), views));
        assertEquals(before, views);
        assertTrue(engine.cascadeCancelOrder(t2.id(), views).isEmpty());
        TaskGroupDeniedException missingParent = assertThrows(TaskGroupDeniedException.class,
                () -> engine.cascadeCancelOrder(Fixtures.id(999), views));
        assertEquals("RTS-CORE-002", missingParent.code());
        Map<TaskId, TaskView> missingChild = new LinkedHashMap<>(views);
        missingChild.remove(g1.id());
        TaskGroupDeniedException missing = assertThrows(TaskGroupDeniedException.class,
                () -> engine.cascadeCancelOrder(t1.id(), missingChild));
        assertEquals("RTS-CORE-002", missing.code());
    }
}
