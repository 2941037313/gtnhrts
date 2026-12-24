package com.gtnhrts.rts.test.core.task;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.task.model.*;
import com.gtnhrts.rts.core.task.store.*;
import com.gtnhrts.rts.test.core.task.testkit.*;
import com.gtnhrts.rts.test.testkit.FakeClock;
import com.gtnhrts.rts.test.testkit.FakeMainThread;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TaskRecoveryTest {

    @Test
    void loadDerivesEveryNonTerminalStateToRecoveringWithoutWritingAndPreservesEvidence() {
        TaskFixtures.Harness setup = TaskFixtures.harness();
        List<TaskRecord> tasks = new ArrayList<>();
        List<TaskGroupRecord> groups = new ArrayList<>();
        List<TaskId> order = new ArrayList<>();
        TaskKind kind = TaskFixtures.KIND_A;
        TaskFailure failure = TaskFixtures.failure("RTS-CORE-007");
        InstructionId active = TaskFixtures.instruction(77);
        TaskProgress progress = TaskFixtures.progress(2, 5);
        int index = 0;
        for (TaskState state : TaskState.values()) {
            TaskId id = new SequenceTaskIds(100 + index++).next();
            order.add(id);
            TaskFailure storedFailure = state == TaskState.NEEDS_ATTENTION || state == TaskState.FAILED
                    ? failure : null;
            InstructionId instr = state == TaskState.RUNNING ? active : null;
            String wait = state == TaskState.WAITING ? "rts.core.task.test.wait" : null;
            long waitUntil = state == TaskState.WAITING ? 90L : 0L;
            tasks.add(new TaskRecord(id, new TaskSpec(kind, "rts.core.task.test", null, Map.of("n", state.name())),
                    state, progress, 10L, storedFailure, instr, wait, waitUntil, false,
                    1L, 2L, 3L, 4L));
            groups.add(new TaskGroupRecord(id, List.of(), 0L));
        }
        groups.add(0, new TaskGroupRecord(null, order, 1L));
        TaskDocument seeded = new TaskDocument(1, tasks, groups);
        FakeTaskStore store = new FakeTaskStore().seed(seeded, "sha256:seed");
        RecordingSink sink = new RecordingSink();
        ManualTicker ticker = new ManualTicker(50L);
        TaskRuntime runtime = new TaskRuntime(TaskFixtures.PLAYER, store, ticker,
                new FakeMainThread(true, sink), new FakeClock(9L), sink, new SequenceTaskIds(500));
        TaskServiceImpl service = new TaskServiceImpl(runtime);
        assertEquals(1, store.loadCalls);
        assertEquals(0, store.saveCalls);
        assertFalse(runtime.storeStatus().blocked());
        assertTrue(sink.events().isEmpty());

        int i = 0;
        for (TaskState state : TaskState.values()) {
            TaskId id = order.get(i++);
            TaskView view = runtime.find(id).orElseThrow();
            if (state.isTerminal()) {
                assertEquals(state, view.state());
                assertEquals(10L, view.revision());
                assertEquals(2L, runtime.facts(id).stateSinceTick());
                assertEquals(4L, runtime.facts(id).updatedAtTick());
            } else {
                assertEquals(TaskState.RECOVERING, view.state());
                assertEquals(11L, view.revision());
                assertEquals(50L, runtime.facts(id).stateSinceTick());
                assertEquals(50L, runtime.facts(id).updatedAtTick());
                assertEquals(1L, runtime.facts(id).createdAtTick());
                assertEquals(3L, runtime.facts(id).lastProgressTick());
                assertNull(runtime.facts(id).waitReasonKey());
                assertEquals(0L, runtime.facts(id).waitUntilTick());
                assertFalse(runtime.facts(id).wakeRequested());
                assertEquals(progress, view.progress());
                assertEquals(state == TaskState.RUNNING ? active : null, view.activeInstruction());
                assertNull(view.failure()); // stored failure is preserved internally, not exposed in RECOVERING
            }
        }
        // Raw persisted document is unchanged; recovery derivation is in-memory only.
        assertEquals(seeded, store.storedDoc);
        assertEquals("sha256:seed", store.checksum);
        TaskId recoveredDraft = order.get(TaskState.DRAFT.ordinal());
        // Only CANCEL is accepted directly on RECOVERING by apply.
        int saves = store.saveCalls;
        TaskOutcome startRejected = service.apply(recoveredDraft, TaskAction.START, 11L);
        assertFalse(startRejected.accepted());
        assertEquals("RTS-CORE-003", startRejected.failure().code());
        assertEquals(TaskState.RECOVERING, startRejected.state());
        assertEquals(11L, startRejected.revision());
        assertEquals(saves, store.saveCalls);
        TaskOutcome cancelled = service.apply(recoveredDraft, TaskAction.CANCEL, 11L);
        assertTrue(cancelled.accepted());
        assertEquals(TaskState.CANCELLED, cancelled.state());
        assertEquals(12L, cancelled.revision());
        assertEquals(1, store.saveCalls);
        assertEquals("sha256:seed", store.lastExpectedChecksum);

        // LedgerTaskLookup view over the same recovered records.
        TaskId recoveredNeeds = order.get(TaskState.NEEDS_ATTENTION.ordinal());
        assertTrue(runtime.exists(recoveredNeeds));
        assertEquals(Optional.of(TaskFixtures.PLAYER), runtime.scopeOf(recoveredNeeds));
        assertEquals(TaskState.RECOVERING, runtime.state(recoveredNeeds));
        TaskId absent = new SequenceTaskIds(999).next();
        assertFalse(runtime.exists(absent));
        assertEquals(Optional.empty(), runtime.scopeOf(absent));
        assertNull(runtime.state(absent));
        assertFalse(runtime.isDirectParentChild(recoveredNeeds, absent));
    }

    @Test
    void internalTransitionsInstructionStateAndIdempotence() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(10);
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskRuntime r = h.service.runtime();
        int saves = h.store.saveCalls;
        assertRule("RTS-CORE-003", () -> r.enterWaiting(id, "rts.core.task.wait", 0L));
        assertRule("RTS-CORE-003", () -> r.wake(id));
        assertRule("RTS-CORE-003", () -> r.completeTask(id));
        assertRule("RTS-CORE-003", () -> r.failTask(id, TaskFixtures.failure("RTS-CORE-007")));
        assertRule("RTS-CORE-003", () -> r.needsAttention(id, TaskFixtures.failure("RTS-CORE-007")));
        assertRule("RTS-CORE-006", () -> r.setActiveInstruction(id, TaskFixtures.instruction(1)));
        assertEquals(saves, h.store.saveCalls);
        TaskView progressed = r.reportProgress(id, TaskFixtures.progress(1, 3));
        assertEquals(2L, progressed.revision());
        assertEquals(TaskState.DRAFT, progressed.state());
        assertEquals(10L, r.facts(id).lastProgressTick());
        TaskProgress before = progressed.progress();
        h.ticker.set(11);
        TaskView same = r.reportProgress(id, before);
        assertEquals(2L, same.revision());
        assertEquals(saves + 1, h.store.saveCalls);
        h.ticker.set(12);
        assertTrue(r.apply(id, TaskAction.START, 2L).accepted());
        TaskView ready = r.find(id).orElseThrow();
        assertEquals(TaskState.READY, ready.state());
        assertEquals(3L, ready.revision());
        assertRule("RTS-CORE-006", () -> r.setActiveInstruction(id, TaskFixtures.instruction(1)));
        h.ticker.set(13);
        TaskView running = r.enterRunning(id);
        assertEquals(TaskState.RUNNING, running.state());
        assertEquals(4L, running.revision());
        assertRule("RTS-CORE-003", () -> r.enterRunning(id));
        h.ticker.set(14);
        TaskView active = r.setActiveInstruction(id, TaskFixtures.instruction(1));
        assertEquals(TaskFixtures.instruction(1), active.activeInstruction());
        assertEquals(5L, active.revision());
        int savesBeforeReject = h.store.saveCalls;
        assertRule("RTS-CORE-006", () -> r.setActiveInstruction(id, TaskFixtures.instruction(2)));
        assertRule("RTS-CORE-008", () -> r.completeTask(id));
        assertRule("RTS-CORE-008", () -> r.failTask(id, TaskFixtures.failure("RTS-CORE-007")));
        assertEquals(savesBeforeReject, h.store.saveCalls);
        assertEquals(TaskFixtures.instruction(1), r.find(id).orElseThrow().activeInstruction());
        assertEquals(5L, r.find(id).orElseThrow().revision());

        h.ticker.set(15);
        TaskView moreProgress = r.reportProgress(id, TaskFixtures.progress(2, 3));
        assertEquals(6L, moreProgress.revision());
        assertEquals(TaskFixtures.progress(2, 3), moreProgress.progress());
        assertEquals(15L, r.facts(id).lastProgressTick());
        assertRule("RTS-CORE-001", () -> r.enterWaiting(id, "  ", 10L));
        assertRule("RTS-CORE-001", () -> r.enterWaiting(id, "rts.core.task.wait", -1L));
        h.ticker.set(16);
        TaskView waiting = r.enterWaiting(id, "rts.core.task.wait", 100L);
        assertEquals(TaskState.WAITING, waiting.state());
        assertEquals(7L, waiting.revision());
        assertEquals("rts.core.task.wait", r.facts(id).waitReasonKey());
        assertEquals(100L, r.facts(id).waitUntilTick());
        assertFalse(r.facts(id).wakeRequested());
        h.ticker.set(17);
        TaskView woke = r.wake(id);
        assertEquals(TaskState.RUNNING, woke.state());
        assertEquals(8L, woke.revision());
        assertNull(r.facts(id).waitReasonKey());
        assertEquals(0L, r.facts(id).waitUntilTick());
        assertFalse(r.facts(id).wakeRequested());
        assertEquals(TaskFixtures.instruction(1), woke.activeInstruction());

        assertRule("RTS-CORE-007", () -> r.clearActiveInstruction(id, TaskFixtures.instruction(2)));
        h.ticker.set(18);
        TaskView cleared = r.clearActiveInstruction(id, TaskFixtures.instruction(1));
        assertEquals(9L, cleared.revision());
        assertNull(cleared.activeInstruction());
        assertRule("RTS-CORE-007", () -> r.clearActiveInstruction(id, TaskFixtures.instruction(1)));
        h.ticker.set(19);
        TaskView active2 = r.setActiveInstruction(id, TaskFixtures.instruction(3));
        assertEquals(10L, active2.revision());
        h.ticker.set(20);
        TaskView waitingActive = r.enterWaiting(id, "rts.core.task.test.wait2", 0L);
        assertEquals(11L, waitingActive.revision());
        assertEquals(TaskState.WAITING, waitingActive.state());
        h.ticker.set(21);
        TaskFailure failure = TaskFixtures.failure("RTS-CORE-007");
        TaskView attention = r.needsAttention(id, failure);
        assertEquals(TaskState.NEEDS_ATTENTION, attention.state());
        assertEquals(12L, attention.revision());
        assertEquals(failure, attention.failure());
        assertEquals(TaskFixtures.instruction(3), attention.activeInstruction());
        assertNull(r.facts(id).waitReasonKey());
        TaskOutcome acknowledged = r.apply(id, TaskAction.ACKNOWLEDGE, 12L);
        assertTrue(acknowledged.accepted());
        assertEquals(TaskState.PAUSED, acknowledged.state());
        assertEquals(13L, acknowledged.revision());
        assertNull(r.find(id).orElseThrow().failure());
        assertEquals(TaskFixtures.instruction(3), r.find(id).orElseThrow().activeInstruction());
        h.ticker.set(22);
        TaskView finalClear = r.clearActiveInstruction(id, TaskFixtures.instruction(3));
        assertEquals(14L, finalClear.revision());
        assertNull(finalClear.activeInstruction());

        // Cancelling with an active instruction retains it and terminal clear/mutations reject 007/003.
        TaskId other = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(h.service.apply(other, TaskAction.START, 1L).accepted());
        r.enterRunning(other);
        r.setActiveInstruction(other, TaskFixtures.instruction(9));
        TaskOutcome cancelled = h.service.apply(other, TaskAction.CANCEL, 4L);
        assertTrue(cancelled.accepted());
        assertEquals(5L, cancelled.revision());
        assertEquals(TaskFixtures.instruction(9), r.find(other).orElseThrow().activeInstruction());
        assertRule("RTS-CORE-007", () -> r.clearActiveInstruction(other, TaskFixtures.instruction(9)));
        assertRule("RTS-CORE-003", () -> r.reportProgress(other, TaskFixtures.progress(0, 0)));
        assertRule("RTS-CORE-001", () -> r.reportProgress(id, null));
        assertRule("RTS-CORE-006", () -> r.setActiveInstruction(id, null));
        assertRule("RTS-CORE-007", () -> r.clearActiveInstruction(other, null));
        assertRule("RTS-CORE-001", () -> r.failTask(id, null));
        assertRule("RTS-CORE-001", () -> r.needsAttention(id, null));
        assertRule("RTS-CORE-001", () -> r.failRecovery(id, null));
        assertRule("RTS-CORE-001", () -> r.facts(null));
    }

    @Test
    void completionFailureCascadeAndParentWakeOnlyWhileWaiting() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        TaskRuntime r = h.service.runtime();
        h.ticker.set(1);
        TaskId parent = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskId childA = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, h.service.find(parent).orElseThrow())).taskId();
        TaskId childB = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, h.service.find(parent).orElseThrow())).taskId();
        TaskId grandB = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(childB).orElseThrow())).taskId();
        h.ticker.set(2);
        long parentStartRev = h.service.find(parent).orElseThrow().revision();
        assertTrue(h.service.apply(parent, TaskAction.START, parentStartRev).accepted());
        r.enterRunning(parent);
        r.enterWaiting(parent, "rts.core.task.test.children", 100L);
        TaskView parentWaiting = r.find(parent).orElseThrow();
        assertEquals(TaskState.WAITING, parentWaiting.state());
        long waitingRev = parentWaiting.revision();
        int saves = h.store.saveCalls;

        assertRule("RTS-CORE-005", () -> r.completeTask(parent));
        assertEquals(saves, h.store.saveCalls);
        assertEquals(waitingRev, r.find(parent).orElseThrow().revision());

        // Child A must finish its instruction and wait cleanly before completion.
        assertTrue(h.service.apply(childA, TaskAction.START, 1L).accepted());
        h.ticker.set(3);
        r.enterRunning(childA);
        r.setActiveInstruction(childA, TaskFixtures.instruction(11));
        assertRule("RTS-CORE-008", () -> r.completeTask(childA));
        r.clearActiveInstruction(childA, TaskFixtures.instruction(11));
        r.enterWaiting(childA, "rts.core.task.test.work", 0L);
        h.ticker.set(4);
        TaskView doneA = r.completeTask(childA);
        assertEquals(TaskState.COMPLETED, doneA.state());
        assertEquals(7L, doneA.revision());
        TaskView parentAfterA = r.find(parent).orElseThrow();
        assertEquals(TaskState.WAITING, parentAfterA.state());
        assertEquals(waitingRev, parentAfterA.revision());
        assertTrue(r.facts(parent).wakeRequested());
        assertEquals(4L, r.facts(parent).updatedAtTick());
        // wake() is the only transition from WAITING to RUNNING; clearing wait/flag bumps parent revision.
        h.ticker.set(5);
        TaskView woken = r.wake(parent);
        assertEquals(TaskState.RUNNING, woken.state());
        assertEquals(waitingRev + 1L, woken.revision());
        assertFalse(r.facts(parent).wakeRequested());
        assertNull(r.facts(parent).waitReasonKey());
        assertEquals(0L, r.facts(parent).waitUntilTick());

        // A non-waiting parent is never modified by a child terminal transition.
        TaskId parent2 = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskId child2 = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A, h.service.find(parent2).orElseThrow())).taskId();
        long parent2StartRev = h.service.find(parent2).orElseThrow().revision();
        assertTrue(h.service.apply(parent2, TaskAction.START, parent2StartRev).accepted());
        assertTrue(h.service.apply(child2, TaskAction.CANCEL, 1L).accepted());
        assertEquals(TaskState.READY, r.find(parent2).orElseThrow().state());
        assertEquals(parent2StartRev + 1L, r.find(parent2).orElseThrow().revision());
        assertFalse(r.facts(parent2).wakeRequested());

        // Child B fails and cascades CANCEL to its non-terminal child; parent is RUNNING so unchanged.
        long childBRev = h.service.find(childB).orElseThrow().revision();
        assertEquals(2L, childBRev); // grandB creation bumped childB's view revision
        assertTrue(h.service.apply(childB, TaskAction.START, childBRev).accepted());
        r.enterRunning(childB);
        r.setActiveInstruction(childB, TaskFixtures.instruction(12));
        assertRule("RTS-CORE-008", () -> r.failTask(childB, TaskFixtures.failure("RTS-CORE-007")));
        r.clearActiveInstruction(childB, TaskFixtures.instruction(12));
        long parentRevBefore = r.find(parent).orElseThrow().revision();
        TaskView failedB = r.failTask(childB, TaskFixtures.failure("RTS-CORE-007"));
        assertEquals(TaskState.FAILED, failedB.state());
        assertEquals(TaskFixtures.failure("RTS-CORE-007"), failedB.failure());
        assertEquals(TaskState.CANCELLED, r.find(grandB).orElseThrow().state());
        assertEquals(2L, r.find(grandB).orElseThrow().revision());
        assertEquals(parentRevBefore, r.find(parent).orElseThrow().revision());
        assertFalse(r.facts(parent).wakeRequested());

        // With all direct children terminal, completing the WAITING parent is allowed.
        h.ticker.set(7);
        TaskView waitingAgain = r.enterWaiting(parent, "rts.core.task.test.final", 0L);
        long parentRevBeforeComplete = waitingAgain.revision();
        assertEquals(TaskState.WAITING, waitingAgain.state());
        h.ticker.set(8);
        TaskView parentDone = r.completeTask(parent);
        assertEquals(TaskState.COMPLETED, parentDone.state());
        assertEquals(parentRevBeforeComplete + 1L, parentDone.revision());
        assertNull(parentDone.failure());
        assertFalse(r.facts(parent).wakeRequested());
        assertNull(r.facts(parent).waitReasonKey());
        assertRule("RTS-CORE-003", () -> r.enterRunning(parent));
    }

    @Test
    void finishRecoveryFailRecoveryAndActiveInstructionGuards() {
        TaskKind kind = TaskFixtures.KIND_A;
        TaskFailure failure = TaskFixtures.failure("RTS-CORE-012");
        InstructionId active = TaskFixtures.instruction(55);
        TaskId p = new SequenceTaskIds(701).next();
        TaskId c = new SequenceTaskIds(702).next();
        TaskId g = new SequenceTaskIds(703).next();
        TaskId q = new SequenceTaskIds(704).next();
        TaskId rr = new SequenceTaskIds(705).next();
        TaskSpec ps = new TaskSpec(kind, "rts.core.task.test", null, Map.of());
        TaskSpec cs = new TaskSpec(kind, "rts.core.task.test.child", p, Map.of());
        TaskSpec gs = new TaskSpec(kind, "rts.core.task.test.grand", c, Map.of());
        TaskSpec qs = new TaskSpec(kind, "rts.core.task.test.q", null, Map.of());
        TaskSpec rs = new TaskSpec(kind, "rts.core.task.test.r", q, Map.of());
        TaskProgress pr = TaskFixtures.progress(1, 4);
        List<TaskRecord> tasks = List.of(
                new TaskRecord(p, ps, TaskState.RUNNING, pr, 3L, null, active, null, 0L, false, 1L, 2L, 3L, 4L),
                new TaskRecord(c, cs, TaskState.DRAFT, pr, 1L, null, null, null, 0L, false, 1L, 2L, 3L, 4L),
                new TaskRecord(g, gs, TaskState.PAUSED, pr, 5L, null, null, null, 0L, false, 1L, 2L, 3L, 4L),
                new TaskRecord(q, qs, TaskState.RECOVERING, pr, 2L, null, null, null, 0L, false, 1L, 2L, 3L, 4L),
                new TaskRecord(rr, rs, TaskState.READY, pr, 1L, null, null, null, 0L, false, 1L, 2L, 3L, 4L));
        // Valid tree: root [p, q]; p->[c]; c->[g]; q->[rr].
        List<TaskGroupRecord> groups = List.of(
                new TaskGroupRecord(null, List.of(p, q), 2L),
                new TaskGroupRecord(p, List.of(c), 1L),
                new TaskGroupRecord(c, List.of(g), 4L),
                new TaskGroupRecord(g, List.of(), 0L),
                new TaskGroupRecord(q, List.of(rr), 5L),
                new TaskGroupRecord(rr, List.of(), 0L));
        TaskDocument seed = new TaskDocument(1, tasks, groups);
        FakeTaskStore store = new FakeTaskStore().seed(seed, "sha256:recovery-seed");
        RecordingSink sink = new RecordingSink();
        ManualTicker ticker = new ManualTicker(50L);
        TaskRuntime r = new TaskRuntime(TaskFixtures.PLAYER, store, ticker,
                new FakeMainThread(true, sink), new FakeClock(9L), sink, new SequenceTaskIds(800));
        TaskServiceImpl service = new TaskServiceImpl(r);
        // All five tasks were non-terminal on disk and now recover at rev+1, stateSince 50.
        assertEquals(TaskState.RECOVERING, r.find(p).orElseThrow().state());
        assertEquals(4L, r.find(p).orElseThrow().revision());
        assertEquals(active, r.find(p).orElseThrow().activeInstruction());
        assertEquals(TaskState.RECOVERING, r.find(c).orElseThrow().state());
        assertEquals(2L, r.find(c).orElseThrow().revision());
        assertEquals(TaskState.RECOVERING, r.find(q).orElseThrow().state());
        assertEquals(3L, r.find(q).orElseThrow().revision());
        assertTrue(r.isDirectParentChild(p, c));
        assertTrue(r.isDirectParentChild(c, g));
        assertFalse(r.isDirectParentChild(p, g));
        int saves = store.saveCalls;

        assertRule("RTS-CORE-001", () -> r.finishRecovery(c, true, null));
        assertEquals(saves, store.saveCalls);
        assertCodeOutcome("RTS-CORE-003", service.apply(c, TaskAction.ACKNOWLEDGE, 2L));
        assertRule("RTS-CORE-008", () -> r.finishRecovery(p, false, null));
        assertEquals(saves, store.saveCalls);
        ticker.set(51L);
        TaskView needs = r.finishRecovery(c, true, failure);
        assertEquals(TaskState.NEEDS_ATTENTION, needs.state());
        assertEquals(3L, needs.revision());
        assertEquals(failure, needs.failure());
        assertEquals("sha256:recovery-seed", store.lastExpectedChecksum);
        TaskOutcome ack = service.apply(c, TaskAction.ACKNOWLEDGE, 3L);
        assertTrue(ack.accepted());
        assertEquals(TaskState.PAUSED, ack.state());
        assertEquals(4L, ack.revision());
        assertNull(r.find(c).orElseThrow().failure());
        TaskOutcome resume = service.apply(c, TaskAction.RESUME, 4L);
        assertTrue(resume.accepted());
        assertEquals(TaskState.READY, resume.state());
        assertEquals(5L, resume.revision());
        ticker.set(52L);
        TaskView pausedG = r.finishRecovery(g, false, failure);
        assertEquals(TaskState.PAUSED, pausedG.state());
        assertEquals(7L, pausedG.revision());
        assertNull(pausedG.failure());
        assertRule("RTS-CORE-003", () -> r.finishRecovery(g, false, null));
        int savesBeforeFailCascade = store.saveCalls;
        TaskView failedQ = r.failRecovery(q, failure);
        assertEquals(TaskState.FAILED, failedQ.state());
        assertEquals(4L, failedQ.revision());
        assertEquals(failure, failedQ.failure());
        assertEquals(TaskState.CANCELLED, r.find(rr).orElseThrow().state());
        assertEquals(3L, r.find(rr).orElseThrow().revision());
        assertEquals(savesBeforeFailCascade + 1, store.saveCalls);
        assertRule("RTS-CORE-003", () -> r.failRecovery(q, failure));
        assertRule("RTS-CORE-002", () -> r.failRecovery(new SequenceTaskIds(999).next(), failure));
        ticker.set(53L);
        TaskView cleared = r.clearActiveInstruction(p, active);
        assertEquals(TaskState.RECOVERING, cleared.state());
        assertEquals(5L, cleared.revision());
        assertNull(cleared.activeInstruction());
        TaskView pausedP = r.finishRecovery(p, false, null);
        assertEquals(TaskState.PAUSED, pausedP.state());
        assertEquals(6L, pausedP.revision());
    }

    @Test
    void taskKindRegistryRejectsDuplicateKindAndDuplicateDriverWithoutMutation() {
        TaskKindRegistry registry = new TaskKindRegistry();
        TaskDriver a = TaskFixtures.noopDriver(TaskFixtures.KIND_A);
        TaskDriver b = TaskFixtures.noopDriver(TaskFixtures.KIND_B);
        registry.register(TaskFixtures.KIND_A, a);
        assertEquals(Optional.of(a), registry.find(TaskFixtures.KIND_A));
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(TaskFixtures.KIND_A, b));
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(TaskFixtures.KIND_B, a));
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(TaskFixtures.KIND_B, TaskFixtures.noopDriver(TaskFixtures.KIND_A)));
        assertEquals(Optional.of(a), registry.find(TaskFixtures.KIND_A));
        assertEquals(Optional.empty(), registry.find(TaskFixtures.KIND_B));
        assertEquals(1, registry.size());
        registry.register(b);
        assertEquals(Optional.of(b), registry.find(TaskFixtures.KIND_B));
        assertThrows(NullPointerException.class, () -> registry.register(TaskFixtures.KIND_A, null));
        assertThrows(NullPointerException.class, () -> registry.find(null));
        TaskFixtures.Harness h = TaskFixtures.harness();
        assertThrows(IllegalArgumentException.class,
                () -> h.service.registerDriver(TaskFixtures.noopDriver(TaskFixtures.KIND_A)));
        RecordingSink sink = new RecordingSink();
        TaskKindRegistry shared = new TaskKindRegistry();
        TaskRuntime wired = new TaskRuntime(TaskFixtures.PLAYER, new FakeTaskStore(),
                new ManualTicker(), new FakeMainThread(true, sink), new FakeClock(1L), sink,
                new SequenceTaskIds(), shared);
        wired.registerDriver(a);
        assertEquals(Optional.of(a), shared.find(TaskFixtures.KIND_A));
        TaskServiceImpl assembled = new TaskServiceImpl(wired);
        assertThrows(IllegalArgumentException.class,
                () -> assembled.registerDriver(TaskFixtures.noopDriver(TaskFixtures.KIND_A)));
    }

    @Test
    void reloadedNeedsAttentionRetainsFailureForPendingRecovery() {
        TaskId id = new SequenceTaskIds(950).next();
        TaskFailure original = new TaskFailure("RTS-CORE-009", "rts.core.task.instruction-pending",
                Map.of("taskId", id.canonical()), true);
        TaskSpec spec = new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", null, Map.of());
        TaskDocument seeded = new TaskDocument(1,
                List.of(new TaskRecord(id, spec, TaskState.NEEDS_ATTENTION, TaskFixtures.progress(3, 7),
                        5L, original, TaskFixtures.instruction(33), null, 0L, false, 1L, 2L, 3L, 4L)),
                List.of(new TaskGroupRecord(null, List.of(id), 1L),
                        new TaskGroupRecord(id, List.of(), 0L)));
        FakeTaskStore store = new FakeTaskStore().seed(seeded, "sha256:needs");
        RecordingSink sink = new RecordingSink();
        TaskRuntime runtime = new TaskRuntime(TaskFixtures.PLAYER, store, new ManualTicker(7L),
                new FakeMainThread(true, sink), new FakeClock(1L), sink, new SequenceTaskIds(951));
        TaskView recovering = runtime.find(id).orElseThrow();
        assertEquals(TaskState.RECOVERING, recovering.state());
        assertEquals(6L, recovering.revision());
        assertNull(recovering.failure()); // TaskView hides failure while RECOVERING.
        // P020 must clear the preserved active instruction before recovery can finish.
        assertRule("RTS-CORE-008", () -> runtime.finishRecovery(id, true, null));
        TaskView cleared = runtime.clearActiveInstruction(id, TaskFixtures.instruction(33));
        assertNull(cleared.activeInstruction());
        TaskView finished = runtime.finishRecovery(id, true, null);
        assertEquals(TaskState.NEEDS_ATTENTION, finished.state());
        assertEquals(8L, finished.revision());
        assertEquals(original, finished.failure());
        assertEquals(TaskFixtures.progress(3, 7), finished.progress());
        assertEquals(7L, runtime.facts(id).stateSinceTick());
    }

    private static void assertRule(String code, org.junit.jupiter.api.function.Executable call) {
        TaskRuleException failure = assertThrows(TaskRuleException.class, call);
        assertEquals(code, failure.code());
    }

    private static void assertCodeOutcome(String code, TaskOutcome outcome) {
        assertFalse(outcome.accepted());
        assertEquals(code, outcome.failure().code());
    }
}
