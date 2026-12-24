package com.gtnhrts.rts.test.core.task;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.task.model.TaskRuleException;
import com.gtnhrts.rts.test.core.task.testkit.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TaskLifecycleTest {

    @Test
    void createAndApplyTransitionsConserveRevisionAndPersistence() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(5);
        TaskOutcome created = h.service.create(new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", null,
                Map.of("target", "iron")));
        assertTrue(created.accepted());
        assertEquals(TaskAction.CREATE, created.action());
        assertEquals(TaskState.DRAFT, created.state());
        assertEquals(1, created.revision());
        assertNull(created.failure());
        TaskId id = created.taskId();
        TaskView v = h.service.find(id).orElseThrow();
        assertEquals(TaskState.DRAFT, v.state());
        assertEquals(1, v.revision());
        assertEquals(new TaskProgress(0, -1, ""), v.progress());
        assertEquals(5, h.service.runtime().facts(id).createdAtTick());
        assertEquals(5, h.service.runtime().facts(id).lastProgressTick());
        assertEquals(5, h.service.runtime().facts(id).updatedAtTick());
        assertEquals(1, h.store.saveCalls);
        assertNull(h.store.lastExpectedChecksum);
        assertEquals(List.of(id), h.service.rootGroup().orderedChildren());
        assertEquals(1, h.service.rootGroup().revision());

        h.ticker.set(6);
        TaskOutcome start = h.service.apply(id, TaskAction.START, 1);
        assertTrue(start.accepted());
        assertEquals(TaskState.READY, start.state());
        assertEquals(2, start.revision());
        assertEquals(2, h.store.saveCalls);
        assertEquals("sha256:fake-1", h.store.lastExpectedChecksum);
        // READY+START is accepted idempotently without a write or revision change.
        TaskOutcome idempotent = h.service.apply(id, TaskAction.START, 2);
        assertTrue(idempotent.accepted());
        assertEquals(2, idempotent.revision());
        assertEquals(2, h.store.saveCalls);
        assertEquals(6, h.service.runtime().facts(id).stateSinceTick());

        h.ticker.set(7);
        TaskOutcome pause = h.service.apply(id, TaskAction.PAUSE, 2);
        assertEquals(TaskState.PAUSED, pause.state());
        assertEquals(3, pause.revision());
        assertEquals(7, h.service.runtime().facts(id).stateSinceTick());
        TaskOutcome resume = h.service.apply(id, TaskAction.RESUME, 3);
        assertEquals(TaskState.READY, resume.state());
        assertEquals(4, resume.revision());
        assertEquals(4, h.store.saveCalls);
        assertTrue(h.store.lastSaved.tasks().get(0).state() == TaskState.READY);
        assertTrue(h.sink.events().isEmpty());
        assertThrows(NullPointerException.class, () -> h.service.create(null));
        assertThrows(NullPointerException.class, () -> h.service.apply(null, TaskAction.START, 1));
        assertThrows(NullPointerException.class, () -> h.service.apply(id, null, 4));
    }

    @Test
    void invalidActionsUnknownTaskAndCasConflictHaveNoSideEffects() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(3);
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        int saves = h.store.saveCalls;
        TaskOutcome pauseDraft = h.service.apply(id, TaskAction.PAUSE, 1);
        assertRejected(pauseDraft, "RTS-CORE-003", id, TaskState.DRAFT, 1, TaskAction.PAUSE);
        assertEquals(saves, h.store.saveCalls);
        assertRejected(h.service.apply(id, TaskAction.RESUME, 1), "RTS-CORE-003", id, TaskState.DRAFT, 1,
                TaskAction.RESUME);
        assertRejected(h.service.apply(id, TaskAction.ACKNOWLEDGE, 1), "RTS-CORE-003", id,
                TaskState.DRAFT, 1, TaskAction.ACKNOWLEDGE);
        assertRejected(h.service.apply(id, TaskAction.CREATE, 1), "RTS-CORE-003", id,
                TaskState.DRAFT, 1, TaskAction.CREATE);
        assertRejected(h.service.apply(id, TaskAction.REORDER, 1), "RTS-CORE-003", id,
                TaskState.DRAFT, 1, TaskAction.REORDER);
        TaskId unknown = new SequenceTaskIds(999).next();
        TaskOutcome missing = h.service.apply(unknown, TaskAction.START, 0);
        assertFalse(missing.accepted());
        assertEquals(unknown, missing.taskId());
        assertEquals(TaskState.DRAFT, missing.state());
        assertEquals(0, missing.revision());
        assertEquals("RTS-CORE-002", missing.failure().code());

        TaskOutcome stale = h.service.apply(id, TaskAction.START, 99);
        assertRejected(stale, "RTS-CORE-004", id, TaskState.DRAFT, 1, TaskAction.START);
        assertEquals(saves, h.store.saveCalls);
        assertEquals(TaskState.DRAFT, h.service.find(id).orElseThrow().state());
        assertEquals(1, h.service.find(id).orElseThrow().revision());
        assertEquals(1, h.sink.events().size());
        DiagnosticEvent conflict = h.sink.events().get(0);
        assertEquals("RTS-CORE-004", conflict.reasonCode());
        assertEquals(Severity.WARN, conflict.severity());
        assertEquals("core", conflict.moduleId());
        assertEquals(id.canonical(), conflict.operationId());
        assertEquals("task", conflict.sessionId());
        assertEquals("1", conflict.fields().get("revision"));
        assertEquals("DRAFT", conflict.fields().get("state"));
        assertEquals("3", conflict.fields().get("tick"));
        assertEquals(1_700_000_000_000L, conflict.atMs());
    }

    @Test
    void createValidatesKindParamsAndParentAndNeverInvokesDriver() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        TaskOutcome unknownKind = h.service.create(TaskFixtures.rootSpec(TaskKind.of("rts.test.missing")));
        assertFalse(unknownKind.accepted());
        assertEquals("RTS-CORE-001", unknownKind.failure().code());
        assertNull(unknownKind.taskId());
        assertEquals(0, h.store.saveCalls);

        Map<String, String> tooMany = new LinkedHashMap<>();
        for (int i = 0; i < 33; i++) tooMany.put("k" + i, "v");
        TaskOutcome large = h.service.create(new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", null, tooMany));
        assertEquals("RTS-CORE-001", large.failure().code());
        String longValue = "x".repeat(1025);
        TaskOutcome longParam = h.service.create(new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", null,
                Map.of("k", longValue)));
        assertEquals("RTS-CORE-001", longParam.failure().code());
        assertTrue(h.service.rootGroup().orderedChildren().isEmpty());
        assertEquals(0, h.store.saveCalls);

        TaskId missingParent = new SequenceTaskIds(900).next();
        TaskOutcome orphan = h.service.create(new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test",
                missingParent, Map.of()));
        assertEquals("RTS-CORE-005", orphan.failure().code());
        assertEquals(missingParent, orphan.taskId());
        assertEquals(0, orphan.revision());
        assertTrue(h.service.find(missingParent).isEmpty());
        assertEquals(0, h.store.saveCalls);

        TaskOutcome parent = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A));
        TaskOutcome child = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(parent.taskId()).orElseThrow()));
        assertTrue(child.accepted());
        assertEquals(1, h.service.find(parent.taskId()).orElseThrow().children().size());
        assertEquals(List.of(child.taskId()), h.service.find(parent.taskId()).orElseThrow().children());
        assertEquals(List.of(parent.taskId()), h.service.rootGroup().orderedChildren());
        assertEquals(2, h.service.find(parent.taskId()).orElseThrow().revision());
        assertEquals(1, h.service.group(parent.taskId()).revision());
        assertTrue(h.service.rootGroup().revision() == 1);
        // Unknown driver invocation never happens; completion/cancel are pure state persistence.
        TaskId persisted = h.store.storedDoc.tasks().get(0).id();
        assertEquals(parent.taskId(), persisted);

        TaskId terminalParent = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(h.service.apply(terminalParent, TaskAction.CANCEL, 1L).accepted());
        int saves = h.store.saveCalls;
        TaskOutcome lateChild = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, terminalParent));
        assertFalse(lateChild.accepted());
        assertEquals("RTS-CORE-005", lateChild.failure().code());
        assertEquals(terminalParent, lateChild.taskId());
        assertEquals(saves, h.store.saveCalls);
        assertEquals(List.of(parent.taskId(), terminalParent), h.service.rootGroup().orderedChildren());
    }

    @Test
    void cancelCascadesAndTerminalTasksRejectEveryAction() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(1);
        TaskId root = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskSpec rootSpec = h.service.find(root).orElseThrow().spec();
        TaskId child = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, root)).taskId();
        TaskId grand = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, child)).taskId();
        assertRule("RTS-CORE-001", () -> h.service.runtime().enterRunning(null));
        TaskRuleException notReady = assertThrows(TaskRuleException.class,
                () -> h.service.runtime().enterRunning(child));
        assertEquals("RTS-CORE-003", notReady.code());
        assertRule("RTS-CORE-001", () -> h.service.runtime().enterWaiting(child, null, 0));
        TaskRuleException blankReason = assertThrows(TaskRuleException.class,
                () -> h.service.runtime().enterWaiting(child, " ", 0));
        assertEquals("RTS-CORE-001", blankReason.code());

        long rootRev = h.service.find(root).orElseThrow().revision();
        long childRev = h.service.find(child).orElseThrow().revision();
        long grandRev = h.service.find(grand).orElseThrow().revision();
        h.ticker.set(9);
        TaskOutcome cancelled = h.service.apply(root, TaskAction.CANCEL, rootRev);
        assertTrue(cancelled.accepted());
        assertEquals(TaskState.CANCELLED, cancelled.state());
        for (TaskId id : List.of(root, child, grand)) {
            assertEquals(TaskState.CANCELLED, h.service.find(id).orElseThrow().state());
            assertEquals(9, h.service.runtime().facts(id).stateSinceTick());
        }
        assertEquals(rootRev + 1, h.service.find(root).orElseThrow().revision());
        assertEquals(childRev + 1, h.service.find(child).orElseThrow().revision());
        assertEquals(grandRev + 1, h.service.find(grand).orElseThrow().revision());
        long terminalRev = h.service.find(root).orElseThrow().revision();
        int saves = h.store.saveCalls;
        for (TaskAction action : List.of(TaskAction.START, TaskAction.PAUSE, TaskAction.RESUME,
                TaskAction.CANCEL, TaskAction.ACKNOWLEDGE)) {
            TaskOutcome rejected = h.service.apply(root, action, terminalRev);
            assertFalse(rejected.accepted());
            assertEquals("RTS-CORE-003", rejected.failure().code());
            assertEquals(TaskState.CANCELLED, rejected.state());
            assertEquals(terminalRev, rejected.revision());
        }
        assertEquals(saves, h.store.saveCalls);
        assertTrue(h.service.rootGroup().orderedChildren().contains(root));
    }

    @Test
    void mainThreadViolationFailsBeforeStoreOrStateMutation() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        h.mainThread.setMainThread(false);
        com.gtnhrts.rts.core.runtime.MainThreadViolation violation = assertThrows(
                com.gtnhrts.rts.core.runtime.MainThreadViolation.class,
                () -> h.service.apply(id, TaskAction.START, 1));
        assertEquals("RTS-RUN-001", violation.code());
        assertThrows(com.gtnhrts.rts.core.runtime.MainThreadViolation.class,
                () -> h.service.find(id));
        assertEquals(TaskState.DRAFT, h.store.storedDoc.tasks().get(0).state());
        h.mainThread.setMainThread(true);
        assertEquals(TaskState.DRAFT, h.service.find(id).orElseThrow().state());
    }

    private static void assertRejected(TaskOutcome outcome, String code, TaskId id, TaskState state,
            long revision, TaskAction action) {
        assertFalse(outcome.accepted());
        assertEquals(id, outcome.taskId());
        assertEquals(action, outcome.action());
        assertEquals(state, outcome.state());
        assertEquals(revision, outcome.revision());
        assertNotNull(outcome.failure());
        assertEquals(code, outcome.failure().code());
        assertFalse(outcome.failure().messageKey().isEmpty());
    }

    private static void assertRule(String code, org.junit.jupiter.api.function.Executable call) {
        TaskRuleException failure = assertThrows(TaskRuleException.class, call);
        assertEquals(code, failure.code());
    }
}
