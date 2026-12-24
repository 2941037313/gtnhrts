package com.gtnhrts.rts.test.core.task;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.task.model.*;
import com.gtnhrts.rts.core.task.store.*;
import com.gtnhrts.rts.test.core.task.testkit.*;
import com.gtnhrts.rts.test.testkit.FakeClock;
import com.gtnhrts.rts.test.testkit.FakeMainThread;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TaskSchedulerSeamTest {

    private static final TaskKind SEAM_KIND = TaskKind.of("rts.test.seam");

    private static final class RecordingDriver implements TaskDriver {
        private final TaskKind kind;
        final List<String> calls = new ArrayList<>();
        final List<RecoveryReport> reports = new ArrayList<>();
        final List<TaskContext> recoverContexts = new ArrayList<>();
        RuntimeException failRecover;

        RecordingDriver(TaskKind kind) {
            this.kind = kind;
        }

        @Override public TaskKind kind() { return kind; }
        @Override public void onStart(TaskContext c) { calls.add("start"); }
        @Override public void onTick(TaskContext c) { calls.add("tick"); }
        @Override public void onInstructionResult(TaskContext c, InstructionResult r) { calls.add("result"); }
        @Override public void onPause(TaskContext c) { calls.add("pause"); }
        @Override public void onResume(TaskContext c) { calls.add("resume"); }
        @Override public void onCancel(TaskContext c) { calls.add("cancel"); }
        @Override public void onRecover(TaskContext c, RecoveryReport report) {
            calls.add("recover");
            reports.add(report);
            recoverContexts.add(c);
            if (failRecover != null) {
                throw failRecover;
            }
        }
    }

    private static final class MarkerServices implements RtsServices {
        final String marker = "services-marker";
        @Override public <T> Optional<T> find(Class<T> type) {
            return type.isInstance(marker) ? Optional.of(type.cast(marker)) : Optional.empty();
        }
        @Override public <T> T require(Class<T> type) {
            return find(type).orElseThrow(() -> new IllegalStateException("missing service"));
        }
        @Override public boolean has(Class<?> type) { return type.isInstance(marker); }
    }

    @Test
    void markRunningAndMarkWaitingWokenUseExactCasAndClearWaitState() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(1);
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        int saves = h.store.saveCalls;
        assertFalse(h.service.markRunning(id, 1)); // DRAFT is not READY
        assertEquals(saves, h.store.saveCalls);
        assertEquals(TaskState.DRAFT, h.service.find(id).orElseThrow().state());
        assertTrue(h.service.apply(id, TaskAction.START, 1L).accepted()); // READY rev2
        assertFalse(h.service.markRunning(id, 1)); // stale revision
        assertEquals(saves + 1, h.store.saveCalls);
        h.ticker.set(2);
        assertTrue(h.service.markRunning(id, 2));
        TaskView running = h.service.find(id).orElseThrow();
        assertEquals(TaskState.RUNNING, running.state());
        assertEquals(3L, running.revision());
        assertEquals(2L, h.service.runtime().facts(id).stateSinceTick());
        assertEquals(2L, h.service.runtime().facts(id).updatedAtTick());
        assertEquals(saves + 2, h.store.saveCalls);
        assertFalse(h.service.markRunning(id, 3)); // already RUNNING
        assertEquals(saves + 2, h.store.saveCalls);

        h.ticker.set(3);
        h.service.runtime().enterWaiting(id, "rts.core.task.test.wait", 25L);
        assertEquals(Optional.of(new TaskWaitInfo(25L, "rts.core.task.test.wait", false)),
                h.service.waitInfo(id));
        TaskId absent = new SequenceTaskIds(999).next();
        assertEquals(Optional.empty(), h.service.waitInfo(absent));
        assertEquals(Optional.empty(), h.service.waitInfo(null));
        int before = h.store.saveCalls;
        assertFalse(h.service.markWaitingWoken(id, 3)); // stale
        assertEquals(before, h.store.saveCalls);
        h.ticker.set(4);
        assertTrue(h.service.markWaitingWoken(id, 4));
        TaskView woken = h.service.find(id).orElseThrow();
        assertEquals(TaskState.RUNNING, woken.state());
        assertEquals(5L, woken.revision());
        assertEquals(4L, h.service.runtime().facts(id).stateSinceTick());
        assertNull(h.service.runtime().facts(id).waitReasonKey());
        assertEquals(0L, h.service.runtime().facts(id).waitUntilTick());
        assertFalse(h.service.runtime().facts(id).wakeRequested());
        assertEquals(Optional.empty(), h.service.waitInfo(id));
        assertFalse(h.service.markWaitingWoken(id, 5)); // RUNNING, not WAITING
        assertEquals(before + 1, h.store.saveCalls);
    }

    @Test
    void markPausedAndNeedsAttentionCoverPauseAndRecoverySourcesWithCasIdempotence() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(1);
        TaskId a = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        int saves = h.store.saveCalls;
        assertFalse(h.service.markPaused(a, 1)); // DRAFT not pausable
        assertEquals(saves, h.store.saveCalls);
        h.ticker.set(2);
        assertTrue(h.service.apply(a, TaskAction.START, 1L).accepted()); // READY rev2
        assertFalse(h.service.markPaused(a, 1)); // stale
        assertTrue(h.service.markPaused(a, 2));
        TaskView paused = h.service.find(a).orElseThrow();
        assertEquals(TaskState.PAUSED, paused.state());
        assertEquals(3L, paused.revision());
        assertEquals(2L, h.service.runtime().facts(a).updatedAtTick());
        assertEquals(saves + 2, h.store.saveCalls);
        h.ticker.set(3);
        assertFalse(h.service.markPaused(a, 3)); // already PAUSED is false, never a write/no-op true
        assertEquals(3L, h.service.find(a).orElseThrow().revision());
        assertEquals(2L, h.service.runtime().facts(a).updatedAtTick());
        assertEquals(saves + 2, h.store.saveCalls);
        assertFalse(h.service.markPaused(a, 2)); // stale while PAUSED
        assertFalse(h.service.markPaused(null, 3));
        assertFalse(h.service.markPaused(new SequenceTaskIds(901).next(), 0));

        // RUNNING with an active instruction → PAUSED keeps the active id and does not call drivers.
        TaskId b = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(h.service.apply(b, TaskAction.START, 1L).accepted());
        h.service.runtime().enterRunning(b);
        h.service.runtime().setActiveInstruction(b, TaskFixtures.instruction(7));
        long bRunningRev = h.service.find(b).orElseThrow().revision();
        h.ticker.set(5);
        assertTrue(h.service.markPaused(b, bRunningRev));
        TaskView bPaused = h.service.find(b).orElseThrow();
        assertEquals(TaskState.PAUSED, bPaused.state());
        assertEquals(TaskFixtures.instruction(7), bPaused.activeInstruction());

        // WAITING parent woken by a terminal child exposes woken=true; markPaused clears it.
        TaskId parent = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        TaskId child = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_A,
                h.service.find(parent).orElseThrow())).taskId();
        long parentRev = h.service.find(parent).orElseThrow().revision();
        assertTrue(h.service.apply(parent, TaskAction.START, parentRev).accepted());
        h.service.runtime().enterRunning(parent);
        h.ticker.set(6);
        h.service.runtime().enterWaiting(parent, "rts.core.task.test.children", 0L);
        assertTrue(h.service.apply(child, TaskAction.START, 1L).accepted());
        h.service.runtime().enterRunning(child);
        h.service.runtime().completeTask(child);
        long waitingRev = h.service.find(parent).orElseThrow().revision();
        assertEquals(Optional.of(new TaskWaitInfo(0L, "rts.core.task.test.children", true)),
                h.service.waitInfo(parent));
        h.ticker.set(7);
        assertTrue(h.service.markPaused(parent, waitingRev));
        TaskView parentPaused = h.service.find(parent).orElseThrow();
        assertEquals(TaskState.PAUSED, parentPaused.state());
        assertFalse(h.service.runtime().facts(parent).wakeRequested());
        assertNull(h.service.runtime().facts(parent).waitReasonKey());
        assertEquals(Optional.empty(), h.service.waitInfo(parent));

        // NEEDS_ATTENTION from PAUSED and RUNNING, retaining active/progress, clearing wait.
        TaskFailure first = TaskFixtures.failure("RTS-CORE-009");
        TaskFailure second = TaskFixtures.failure("RTS-CORE-012");
        long bRev = h.service.find(b).orElseThrow().revision();
        int beforeNeeds = h.store.saveCalls;
        assertFalse(h.service.markNeedsAttention(b, bRev, null));
        assertFalse(h.service.markNeedsAttention(b, bRev - 1L, first));
        assertEquals(beforeNeeds, h.store.saveCalls);
        h.ticker.set(8);
        assertTrue(h.service.markNeedsAttention(b, bRev, first));
        TaskView bNeeds = h.service.find(b).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, bNeeds.state());
        assertEquals(first, bNeeds.failure());
        assertEquals(TaskFixtures.instruction(7), bNeeds.activeInstruction());
        assertFalse(h.service.markNeedsAttention(b, bNeeds.revision(), first)); // already NEEDS
        assertFalse(h.service.markPaused(b, bNeeds.revision())); // NEEDS not directly pausable
        assertEquals(beforeNeeds + 1, h.store.saveCalls);

        TaskId runningTask = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(h.service.apply(runningTask, TaskAction.START, 1L).accepted());
        h.service.runtime().enterRunning(runningTask);
        h.service.runtime().setActiveInstruction(runningTask, TaskFixtures.instruction(9));
        h.ticker.set(9);
        long runRev = h.service.find(runningTask).orElseThrow().revision();
        assertTrue(h.service.markNeedsAttention(runningTask, runRev, second));
        assertEquals(TaskState.NEEDS_ATTENTION,
                h.service.find(runningTask).orElseThrow().state());
        assertEquals(second, h.service.find(runningTask).orElseThrow().failure());
        assertEquals(TaskFixtures.instruction(9),
                h.service.find(runningTask).orElseThrow().activeInstruction());

        // RECOVERING → PAUSED clears the retained failure; RECOVERING → NEEDS stores new failure.
        assertTrue(h.service.markRecovering(b, bNeeds.revision()));
        assertEquals(TaskState.RECOVERING, h.service.find(b).orElseThrow().state());
        long bRecoveringRev = h.service.find(b).orElseThrow().revision();
        h.ticker.set(10);
        assertTrue(h.service.markPaused(b, bRecoveringRev));
        TaskView bPausedAgain = h.service.find(b).orElseThrow();
        assertEquals(TaskState.PAUSED, bPausedAgain.state());
        assertNull(bPausedAgain.failure());
        // Landing from RECOVERING clears the stale pre-recovery active instruction.
        assertNull(bPausedAgain.activeInstruction());
        long rtRev = h.service.find(runningTask).orElseThrow().revision();
        assertTrue(h.service.markRecovering(runningTask, rtRev));
        long rtRecoveringRev = h.service.find(runningTask).orElseThrow().revision();
        h.ticker.set(11);
        TaskFailure replacement = TaskFixtures.failure("RTS-CORE-012");
        assertTrue(h.service.markNeedsAttention(runningTask, rtRecoveringRev, replacement));
        TaskView rtNeeds = h.service.find(runningTask).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, rtNeeds.state());
        assertEquals(replacement, rtNeeds.failure());
        assertNull(rtNeeds.activeInstruction());
        assertTrue(h.service.runtime().storeStatus().blocked() == false);
    }

    @Test
    void markRecoveringPreservesEvidenceAndDeliverRecoverIsolatedAndFailClosed() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        RecordingDriver driver = new RecordingDriver(SEAM_KIND);
        h.service.registerDriver(driver);
        h.ticker.set(1);
        TaskId id = h.service.create(TaskFixtures.rootSpec(SEAM_KIND)).taskId();
        TaskId missing = new SequenceTaskIds(777).next();
        RecoveryReport report = new RecoveryReport(5L, List.of(), List.of(id), List.of(),
                List.of("RTS-CORE-012"));
        int saves = h.store.saveCalls;
        h.service.deliverRecover(id, report); // DRAFT ineligible
        h.service.deliverRecover(missing, report);
        h.service.deliverRecover(null, report);
        assertTrue(driver.calls.isEmpty());
        assertThrows(NullPointerException.class, () -> h.service.deliverRecover(id, null));

        h.ticker.set(2);
        assertTrue(h.service.markRecovering(id, 1));
        TaskView recovering = h.service.find(id).orElseThrow();
        assertEquals(TaskState.RECOVERING, recovering.state());
        assertEquals(2L, recovering.revision());
        assertEquals(2L, h.service.runtime().facts(id).stateSinceTick());
        assertEquals(2L, h.service.runtime().facts(id).updatedAtTick());
        assertTrue(driver.calls.isEmpty()); // markRecovering never invokes driver
        assertFalse(h.service.markRecovering(id, 2)); // already RECOVERING is false, never a write
        assertEquals(2L, h.service.find(id).orElseThrow().revision());
        assertEquals(saves + 1, h.store.saveCalls);
        assertFalse(h.service.markRecovering(id, 1)); // stale
        assertEquals(saves + 1, h.store.saveCalls);

        h.service.deliverRecover(id, report);
        assertEquals(List.of("recover"), driver.calls);
        assertEquals(List.of(report), driver.reports);
        TaskContext recoverContext = driver.recoverContexts.get(0);
        assertEquals(id, recoverContext.taskId());
        assertEquals(2L, recoverContext.tick());
        assertEquals(TaskState.RECOVERING, recoverContext.view().state());
        assertEquals(2L, recoverContext.view().revision());
        assertFalse(recoverContext.services().has(String.class));
        assertFalse(recoverContext.requestInstruction(new Instruction(
                InstructionId.of(UUID.fromString("00000000-0000-0000-0000-000000000111")),
                id, "rts.test.action", Map.of(), InstructionPolicy.query(5))));
        assertEquals(saves + 1, h.store.saveCalls); // deliverRecover itself never writes

        TaskFailure failure = TaskFixtures.failure("RTS-CORE-012");
        long recRev = h.service.find(id).orElseThrow().revision();
        h.ticker.set(3);
        assertTrue(h.service.markNeedsAttention(id, recRev, failure));
        TaskView needs = h.service.find(id).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, needs.state());
        assertEquals(failure, needs.failure());
        RecoveryReport report2 = new RecoveryReport(6L, List.of(), List.of(id), List.of(),
                List.of("RTS-CORE-009"));
        h.service.deliverRecover(id, report2);
        assertEquals(2, driver.calls.size());
        assertEquals(TaskState.NEEDS_ATTENTION, driver.recoverContexts.get(1).view().state());

        // NEEDS_ATTENTION → RECOVERING preserves stored failure/active, then markPaused clears failure.
        assertTrue(h.service.markRecovering(id, needs.revision()));
        long againRev = h.service.find(id).orElseThrow().revision();
        assertTrue(h.service.markPaused(id, againRev));
        TaskView paused = h.service.find(id).orElseThrow();
        assertEquals(TaskState.PAUSED, paused.state());
        assertNull(paused.failure());
        RecoveryReport report3 = new RecoveryReport(7L, List.of(id), List.of(), List.of(),
                List.of("RTS-CORE-012"));
        h.service.deliverRecover(id, report3);
        assertEquals(3, driver.calls.size());
        assertEquals(TaskState.PAUSED, driver.recoverContexts.get(2).view().state());

        // Driver RuntimeException propagates unchanged with no state/storage mutation.
        RuntimeException injected = new IllegalStateException("recover callback failed");
        driver.failRecover = injected;
        long beforeRev = h.service.find(id).orElseThrow().revision();
        int beforeSaves = h.store.saveCalls;
        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> h.service.deliverRecover(id, report));
        assertSame(injected, thrown);
        assertEquals(beforeRev, h.service.find(id).orElseThrow().revision());
        assertEquals(beforeSaves, h.store.saveCalls);
        assertEquals(TaskState.PAUSED, h.service.find(id).orElseThrow().state());
        driver.failRecover = null;
        h.service.deliverRecover(id, report);
        assertEquals(5, driver.calls.size());

        // Terminal tasks are ineligible; terminal cannot be marked RECOVERING.
        TaskId terminal = h.service.create(TaskFixtures.rootSpec(SEAM_KIND)).taskId();
        assertTrue(h.service.apply(terminal, TaskAction.CANCEL, 1L).accepted());
        int terminalCalls = driver.calls.size();
        h.service.deliverRecover(terminal, report);
        assertEquals(terminalCalls, driver.calls.size());
        assertFalse(h.service.markRecovering(terminal, h.service.find(terminal).orElseThrow().revision()));
        assertFalse(h.service.markRecovering(null, 0L));
    }

    @Test
    void deliverRecoverFailsClosedWhenNoDriverIsRegisteredForKind() {
        TaskId id = new SequenceTaskIds(810).next();
        TaskSpec spec = new TaskSpec(TaskKind.of("rts.test.missing_driver"), "rts.core.task.test",
                null, Map.of());
        TaskRecord task = new TaskRecord(id, spec, TaskState.RECOVERING,
                new TaskProgress(0, -1, ""), 3L, null, null, null, 0L, false, 1L, 2L, 3L, 4L);
        TaskDocument doc = new TaskDocument(1, List.of(task),
                List.of(new TaskGroupRecord(null, List.of(id), 1L),
                        new TaskGroupRecord(id, List.of(), 0L)));
        FakeTaskStore store = new FakeTaskStore().seed(doc, "sha256:missing-driver");
        RecordingSink sink = new RecordingSink();
        ManualTicker ticker = new ManualTicker(9L);
        TaskServiceImpl service = new TaskServiceImpl(TaskFixtures.PLAYER, store, ticker,
                new FakeMainThread(true, sink), new FakeClock(1L), sink, new SequenceTaskIds(811));
        RecoveryReport report = new RecoveryReport(9L, List.of(), List.of(), List.of(), List.of());
        int saves = store.saveCalls;
        assertThrows(IllegalStateException.class, () -> service.deliverRecover(id, report));
        assertEquals(TaskState.RECOVERING, service.find(id).orElseThrow().state());
        assertEquals(4L, service.find(id).orElseThrow().revision());
        assertEquals(saves, store.saveCalls);
        assertTrue(sink.events().isEmpty());
    }

    @Test
    void casPrimitivePropagatesSaveFailureWithRollbackBlockAndDiagnostic() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(h.service.apply(id, TaskAction.START, 1L).accepted()); // READY rev2
        int saves = h.store.saveCalls;
        h.store.failNextSave = true;
        TaskRuleException failed = assertThrows(TaskRuleException.class,
                () -> h.service.markRunning(id, 2));
        assertEquals("RTS-CORE-016", failed.code());
        assertEquals("rts.core.task.persist-failed", failed.messageKey());
        assertEquals(saves + 1, h.store.saveCalls);
        assertEquals(TaskState.READY, h.service.find(id).orElseThrow().state());
        assertEquals(2L, h.service.find(id).orElseThrow().revision());
        assertEquals(TaskState.READY, h.store.storedDoc.byId().get(id).state());
        assertTrue(h.service.runtime().storeStatus().blocked());
        assertEquals(1L, h.sink.count("RTS-CORE-016"));
        // Already blocked: further primitives return false without touching the store again.
        assertFalse(h.service.markRunning(id, 2));
        assertFalse(h.service.markPaused(id, 2));
        assertFalse(h.service.markNeedsAttention(id, 2, TaskFixtures.failure("RTS-CORE-012")));
        assertEquals(saves + 1, h.store.saveCalls);
        assertEquals(1L, h.sink.count("RTS-CORE-016"));
    }

    @Test
    void boundContextDelegatesAdmissionAndRuntimeOperationsForCurrentTickOnly() {
        FakeTaskStore store = new FakeTaskStore();
        ManualTicker ticker = new ManualTicker(1L);
        RecordingSink sink = new RecordingSink();
        FakeMainThread main = new FakeMainThread(true, sink);
        FakeClock clock = new FakeClock(1_700_000_000_000L);
        MarkerServices services = new MarkerServices();
        TaskServiceImpl service = new TaskServiceImpl(TaskFixtures.PLAYER, store, ticker, main,
                clock, sink, new SequenceTaskIds(), services);
        RecordingDriver driver = new RecordingDriver(TaskFixtures.KIND_A);
        service.registerDriver(driver);
        TaskId id = service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(service.apply(id, TaskAction.START, 1L).accepted()); // READY rev2
        assertTrue(service.markRunning(id, 2)); // RUNNING rev3 at tick1
        List<String> admissions = new ArrayList<>();
        boolean[] allow = {true};
        TaskInstructionAdmission admission = (taskId, rev, instruction, tick) -> {
            admissions.add(taskId.canonical() + ":" + rev + ":" + instruction.id().canonical() + ":" + tick);
            return allow[0];
        };
        TaskContext ctx = service.bindContext(id, 1L, admission);
        assertEquals(id, ctx.taskId());
        assertEquals(1L, ctx.tick());
        assertEquals(service.find(id).orElseThrow().spec(), ctx.spec());
        assertEquals(service.find(id).orElseThrow(), ctx.view());
        assertEquals("services-marker", ctx.services().require(String.class));
        assertTrue(ctx.services().has(String.class));
        assertTrue(ctx.services().find(Integer.class).isEmpty());
        InstructionId generated1 = ctx.newInstructionId();
        InstructionId generated2 = ctx.newInstructionId();
        assertNotNull(generated1);
        assertNotNull(generated2);
        assertNotEquals(generated1, generated2);
        InstructionId instructionId = InstructionId.of(
                UUID.fromString("00000000-0000-0000-0000-000000000201"));
        Instruction own = new Instruction(instructionId, id, "rts.test.action", Map.of("k", "v"),
                InstructionPolicy.query(5));
        TaskId otherId = new SequenceTaskIds(902).next();
        Instruction foreign = new Instruction(instructionId, otherId, "rts.test.action",
                Map.of(), InstructionPolicy.query(5));
        int saves = store.saveCalls;
        assertFalse(ctx.requestInstruction(null));
        assertFalse(ctx.requestInstruction(foreign));
        assertTrue(admissions.isEmpty());
        allow[0] = false;
        assertFalse(ctx.requestInstruction(own));
        assertEquals(List.of(id.canonical() + ":3:" + instructionId.canonical() + ":1"), admissions);
        allow[0] = true;
        assertTrue(ctx.requestInstruction(own));
        assertEquals(2, admissions.size());
        assertEquals(TaskState.RUNNING, service.find(id).orElseThrow().state());
        assertEquals(3L, service.find(id).orElseThrow().revision());
        assertEquals(saves, store.saveCalls); // admission callback, not the context, owns gate/executor effects

        ticker.set(2L);
        assertFalse(ctx.requestInstruction(own)); // old context expired with its bound tick
        assertEquals(2, admissions.size());
        TaskContext next = service.bindContext(id, 2L, admission);
        allow[0] = false;
        assertFalse(next.requestInstruction(own));
        assertEquals(id.canonical() + ":3:" + instructionId.canonical() + ":2",
                admissions.get(2));
        allow[0] = true;
        assertTrue(next.requestInstruction(own));
        assertEquals(4, admissions.size());
        next.reportProgress(TaskFixtures.progress(1, 3));
        TaskView progressed = service.find(id).orElseThrow();
        assertEquals(4L, progressed.revision());
        assertEquals(TaskFixtures.progress(1, 3), progressed.progress());
        assertEquals(2L, service.runtime().facts(id).lastProgressTick());
        assertEquals(4L, next.view().revision());
        next.await("rts.core.task.test.wait", 50L);
        assertEquals(TaskState.WAITING, service.find(id).orElseThrow().state());
        assertEquals(Optional.of(new TaskWaitInfo(50L, "rts.core.task.test.wait", false)),
                service.waitInfo(id));
        next.wake();
        assertEquals(TaskState.RUNNING, service.find(id).orElseThrow().state());
        assertEquals(Optional.empty(), service.waitInfo(id));
        next.complete();
        TaskView completed = service.find(id).orElseThrow();
        assertEquals(TaskState.COMPLETED, completed.state());
        assertEquals(7L, completed.revision());
        assertFalse(next.requestInstruction(own)); // completed task no longer RUNNING
        assertEquals(4, admissions.size());
        assertTrue(driver.calls.isEmpty()); // P018 context never calls driver callbacks itself

        ticker.set(3L);
        TaskId second = service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        assertTrue(service.apply(second, TaskAction.START, 1L).accepted());
        assertTrue(service.markRunning(second, 2));
        TaskContext failing = service.bindContext(second, 3L, admission);
        TaskFailure failure = TaskFixtures.failure("RTS-CORE-012");
        failing.fail(failure);
        TaskView failed = service.find(second).orElseThrow();
        assertEquals(TaskState.FAILED, failed.state());
        assertEquals(failure, failed.failure());
        assertEquals(4L, failed.revision());
        assertThrows(IllegalArgumentException.class,
                () -> service.bindContext(new SequenceTaskIds(903).next(), 3L, admission));
        assertThrows(IllegalArgumentException.class, () -> service.bindContext(id, -1L, admission));
        assertThrows(NullPointerException.class, () -> service.bindContext(id, 3L, null));
        assertThrows(NullPointerException.class, () -> service.bindContext(null, 3L, admission));
    }
}
