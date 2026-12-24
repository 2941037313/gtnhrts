package com.gtnhrts.rts.test.core.sched;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.core.action.*;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.sched.*;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import com.gtnhrts.rts.core.task.store.*;
import com.gtnhrts.rts.test.core.task.testkit.*;
import com.gtnhrts.rts.test.testkit.FakeClock;
import com.gtnhrts.rts.test.testkit.FakeMainThread;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

final class SchedulerTickTest {
    static final TaskKind KIND = TaskKind.of("rts.test.act");

    static final class Harness {
        final FakeTaskStore store = new FakeTaskStore();
        final ManualTicker ticker = new ManualTicker(0L);
        final RecordingSink sink = new RecordingSink();
        final FakeClock clock = new FakeClock(1_700_000_000_000L);
        final FakeMainThread main = new FakeMainThread(true, sink);
        final SequenceTaskIds ids = new SequenceTaskIds();
        final MarkerServices services = new MarkerServices();
        final TaskKindRegistry registry = new TaskKindRegistry();
        final TaskRuntime runtime;
        final TaskServiceImpl service;
        final TaskRuntimeScheduleAdapter adapter;
        final ControlStateMachine control = new ControlStateMachine(0L);
        final boolean[] gateOpen = {true};
        final AutoRunGate gate = () -> gateOpen[0];
        final MemoryLog intentLog = new MemoryLog();
        final ScriptedHandler handler = new ScriptedHandler("rts.test.act");
        final InstructionExecutor executor;
        final Driver driver;
        final TaskScheduler scheduler;
        boolean cancelOnYield = true;
        long instructionSequence;

        Harness() { this(SchedulerConfig.standard()); }
        Harness(SchedulerConfig config) {
            runtime = new TaskRuntime(TaskFixtures.PLAYER, store, ticker, main, clock, sink,
                    ids, registry, services);
            service = new TaskServiceImpl(runtime);
            driver = new Driver(KIND, this);
            service.registerDriver(driver);
            adapter = new TaskRuntimeScheduleAdapter(runtime);
            InstructionHandlerRegistry handlers = new InstructionHandlerRegistry();
            handlers.register(handler);
            executor = new InstructionExecutor(handlers, intentLog, services, sink);
            scheduler = new TaskScheduler(config, clock, adapter, control, executor, gate, sink);
        }
        TaskId createRoot() {
            return service.create(TaskFixtures.rootSpec(KIND)).taskId();
        }
        TaskId createReady() {
            TaskId id = createRoot();
            assertTrue(service.apply(id, TaskAction.START, 1L).accepted());
            return id;
        }
        Instruction instruction(TaskId taskId) {
            return new Instruction(InstructionId.of(new UUID(0L, 100_000L + (++instructionSequence))),
                    taskId, "rts.test.act", Map.of(), InstructionPolicy.world(5, cancelOnYield));
        }
        SchedulerTickResult tick(long tick, long worldRevision) {
            ticker.set(tick);
            return scheduler.tick(tick, worldRevision);
        }
    }

    static final class MarkerServices implements RtsServices {
        final String marker = "sched-services";
        @Override public <T> Optional<T> find(Class<T> type) {
            return type.isInstance(marker) ? Optional.of(type.cast(marker)) : Optional.empty();
        }
        @Override public <T> T require(Class<T> type) {
            return find(type).orElseThrow(() -> new IllegalStateException("missing"));
        }
        @Override public boolean has(Class<?> type) { return type.isInstance(marker); }
    }

    static final class MemoryLog implements IntentLog {
        final List<IntentRecord> records = new ArrayList<>();
        @Override public IntentRecord append(IntentRecord record) {
            long seq = record.seq() == 0 ? records.size() + 1L : record.seq();
            IntentRecord assigned = new IntentRecord(record.formatVersion(), seq, record.kind(),
                    record.instructionId(), record.taskId(), record.taskRevision(), record.handlerKind(),
                    record.args(), record.policy(), record.status(), record.code(), record.messageKey(),
                    record.evidence(), record.observedAtTick(), record.recordedAtTick());
            records.add(assigned);
            return assigned;
        }
        @Override public List<IntentRecord> replay() { return List.copyOf(records); }
    }

    static final class ScriptedHandler implements InstructionHandler {
        final String kind;
        final Deque<InstructionStatus> tickStatuses = new ArrayDeque<>();
        boolean beginTerminal;
        ScriptedHandler(String kind) { this.kind = kind; }
        @Override public String kind() { return kind; }
        @Override public InstructionResult begin(InstructionContext c, Instruction i) {
            if (beginTerminal) return completed(i.id(), c.tick());
            return InstructionResult.running(i.id(), "rts.core.sched.testRunning", c.tick());
        }
        @Override public InstructionResult tick(InstructionContext c) {
            if (c.cancelRequested()) return cancelled(c.instructionId(), c.tick());
            InstructionStatus next = tickStatuses.pollFirst();
            if (next == InstructionStatus.UNCERTAIN) {
                return InstructionResult.terminal(c.instructionId(), next, "RTS-CORE-009",
                        "rts.core.sched.testUncertain", Map.of("test", "uncertain"), c.tick());
            }
            if (next == InstructionStatus.FAILED) {
                return InstructionResult.terminal(c.instructionId(), next, "RTS-CORE-012",
                        "rts.core.sched.testFailed", Map.of("test", "failed"), c.tick());
            }
            if (next == InstructionStatus.COMPLETED) return completed(c.instructionId(), c.tick());
            return InstructionResult.running(c.instructionId(), "rts.core.sched.testRunning", c.tick());
        }
        @Override public InstructionResult reconcile(InstructionContext c, Instruction i) {
            return completed(i.id(), c.tick());
        }
        private static InstructionResult completed(InstructionId id, long tick) {
            return InstructionResult.terminal(id, InstructionStatus.COMPLETED, "", "",
                    Map.of("test", "done"), tick);
        }
        private static InstructionResult cancelled(InstructionId id, long tick) {
            return InstructionResult.terminal(id, InstructionStatus.CANCELLED, "", "",
                    Map.of("cancelled", "true"), tick);
        }
    }

    static final class Driver implements TaskDriver {
        final TaskKind kind;
        final Harness harness;
        final List<String> events = new ArrayList<>();
        final List<InstructionResult> results = new ArrayList<>();
        final List<InstructionId> admitted = new ArrayList<>();
        final List<TaskContext> recoverContexts = new ArrayList<>();
        Consumer<TaskContext> onTickAction;
        Consumer<TaskContext> onResultAction;
        Consumer<TaskContext> onStartAction;
        Consumer<TaskContext> onResumeAction;
        Consumer<TaskContext> onCancelAction;
        Consumer<TaskContext> onPauseAction;
        Driver(TaskKind kind, Harness harness) { this.kind = kind; this.harness = harness; }
        @Override public TaskKind kind() { return kind; }
        @Override public void onStart(TaskContext c) {
            events.add("start");
            if (onStartAction != null) onStartAction.accept(c);
        }
        @Override public void onTick(TaskContext c) {
            events.add("tick");
            if (onTickAction != null) onTickAction.accept(c);
        }
        @Override public void onInstructionResult(TaskContext c, InstructionResult r) {
            events.add("result:" + r.status().name());
            results.add(r);
            if (onResultAction != null) onResultAction.accept(c);
        }
        @Override public void onPause(TaskContext c) {
            events.add("pause");
            if (onPauseAction != null) onPauseAction.accept(c);
        }
        @Override public void onResume(TaskContext c) {
            events.add("resume");
            if (onResumeAction != null) onResumeAction.accept(c);
        }
        @Override public void onCancel(TaskContext c) {
            events.add("cancel");
            if (onCancelAction != null) onCancelAction.accept(c);
        }
        @Override public void onRecover(TaskContext c, RecoveryReport r) {
            events.add("recover");
            recoverContexts.add(c);
        }
        void requestOnTick() {
            onTickAction = c -> {
                Instruction instruction = harness.instruction(c.taskId());
                if (c.requestInstruction(instruction)) admitted.add(instruction.id());
            };
        }
    }

    @Test
    void readyTaskRunsWaitsForTimerThenWakesAndRuns() {
        Harness h = new Harness();
        TaskId id = h.createReady();
        final int[] ticks = {0};
        h.driver.onTickAction = c -> {
            ticks[0]++;
            if (ticks[0] == 1) c.await("rts.core.sched.wait", 10L);
        };
        SchedulerTickResult first = h.tick(1L, 0L);
        assertEquals(List.of(id), first.serviced());
        assertEquals(List.of("start", "tick"), h.driver.events);
        assertEquals(TaskState.WAITING, h.service.find(id).orElseThrow().state());
        assertEquals(Optional.of(new TaskSchedulePort.WaitInfo(10L, "rts.core.sched.wait", false)),
                h.adapter.waitInfo(id));
        assertNull(h.control.currentLease());
        assertNull(h.scheduler.snapshot().leaseTaskId());
        assertEquals(List.of(id), h.scheduler.snapshot().serviceOrder());

        SchedulerTickResult waiting = h.tick(2L, 0L);
        assertTrue(waiting.serviced().isEmpty());
        assertEquals(TaskState.WAITING, h.service.find(id).orElseThrow().state());
        h.ticker.set(10L);
        SchedulerTickResult due = h.tick(10L, 0L);
        assertEquals(List.of(id), due.serviced());
        assertEquals(TaskState.RUNNING, h.service.find(id).orElseThrow().state());
        assertEquals(List.of("start", "tick", "tick"), h.driver.events);
        assertNull(h.scheduler.snapshot().leaseTaskId());
        assertNull(h.control.currentLease());
    }

    @Test
    void sameTickIsIdempotentAndDriverFailureIsIsolatedAsNeedsAttention() {
        Harness h = new Harness();
        TaskId id = h.createReady();
        SchedulerTickResult first = h.tick(1L, 0L);
        assertEquals(List.of(id), first.serviced());
        SchedulerTickResult duplicate = h.tick(1L, 0L);
        assertTrue(duplicate.serviced().isEmpty());
        assertTrue(duplicate.codes().isEmpty());
        assertEquals(List.of("start", "tick"), h.driver.events);
        assertThrows(IllegalArgumentException.class, () -> h.tick(0L, 0L));

        Harness failing = new Harness();
        TaskId failedId = failing.createReady();
        failing.driver.onTickAction = c -> { throw new IllegalStateException("driver boom"); };
        SchedulerTickResult result = failing.tick(1L, 0L);
        assertTrue(result.codes().contains("RTS-CORE-012"));
        TaskView view = failing.service.find(failedId).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-012", view.failure().code());
    }

    @Test
    void uncertainInstructionResultMarksAttentionDeliversAndClearsActive() {
        Harness h = new Harness();
        TaskId id = h.createReady();
        h.driver.requestOnTick();
        SchedulerTickResult admitted = h.tick(1L, 0L);
        assertEquals(1, admitted.admitted().size());
        InstructionId instructionId = admitted.admitted().get(0);
        assertEquals(instructionId, h.service.find(id).orElseThrow().activeInstruction());
        assertTrue(h.executor.isBusy());
        assertNotNull(h.control.currentLease());

        h.handler.tickStatuses.add(InstructionStatus.UNCERTAIN);
        SchedulerTickResult terminal = h.tick(2L, 0L);
        assertTrue(terminal.codes().contains("RTS-CORE-009"));
        assertEquals(1, terminal.delivered().size());
        assertEquals(InstructionStatus.UNCERTAIN, terminal.delivered().get(0).status());
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-009", view.failure().code());
        assertNull(view.activeInstruction());
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        assertEquals(List.of("start", "tick", "result:UNCERTAIN"), h.driver.events);
    }

    @Test
    void immediateTerminalBeginIsDeliveredSameTickAndClearsActive() {
        Harness h = new Harness();
        TaskId id = h.createReady();
        h.handler.beginTerminal = true;
        h.driver.requestOnTick();
        SchedulerTickResult result = h.tick(1L, 0L);
        assertEquals(1, result.admitted().size());
        assertEquals(1, result.delivered().size());
        assertEquals(InstructionStatus.COMPLETED, result.delivered().get(0).status());
        TaskView view = h.service.find(id).orElseThrow();
        assertEquals(TaskState.RUNNING, view.state());
        assertNull(view.activeInstruction());
        assertFalse(h.executor.isBusy());
        assertNull(h.control.currentLease());
        assertEquals(List.of("start", "tick", "result:COMPLETED"), h.driver.events);
    }

    @Test
    void realP018AdapterContractCoversCasContextWaitAndRecover() {
        Harness h = new Harness();
        TaskId id = h.createReady();
        long rev = h.service.find(id).orElseThrow().revision();
        assertFalse(h.adapter.markRunning(id, rev - 1L));
        assertTrue(h.adapter.markRunning(id, rev));
        assertEquals(TaskState.RUNNING, h.service.find(id).orElseThrow().state());
        assertFalse(h.adapter.markRunning(id, h.service.find(id).orElseThrow().revision()));
        long runningRev = h.service.find(id).orElseThrow().revision();
        h.ticker.set(3L);
        assertNotNull(h.service.runtime().enterWaiting(id, "rts.core.sched.testWait", 30L));
        assertEquals(Optional.of(new TaskSchedulePort.WaitInfo(30L, "rts.core.sched.testWait", false)),
                h.adapter.waitInfo(id));
        long waitRev = h.service.find(id).orElseThrow().revision();
        assertFalse(h.adapter.markWaitingWoken(id, waitRev - 1L));
        assertTrue(h.adapter.markWaitingWoken(id, waitRev));
        assertEquals(TaskState.RUNNING, h.service.find(id).orElseThrow().state());
        List<String> admissions = new ArrayList<>();
        TaskContext context = h.adapter.bindContext(id, 3L,
                (taskId, taskRevision, instruction, tick) -> {
                    admissions.add(taskId.canonical() + ":" + taskRevision + ":" + tick);
                    return AdmissionResult.accepted(InstructionResult.running(instruction.id(),
                            "rts.core.sched.testRunning", tick));
                });
        Instruction instruction = h.instruction(id);
        long requestRev = h.service.find(id).orElseThrow().revision();
        assertTrue(context.requestInstruction(instruction));
        assertEquals(List.of(id.canonical() + ":" + requestRev + ":3"), admissions);
        assertEquals(instruction.id(), h.service.find(id).orElseThrow().activeInstruction());
        long activeRev = h.service.find(id).orElseThrow().revision();
        h.adapter.onInstructionTerminal(id, instruction.id());
        assertNull(h.service.find(id).orElseThrow().activeInstruction());
        assertEquals(activeRev + 1L, h.service.find(id).orElseThrow().revision());
        // Raw recovery transitions are reachable through the P021 adapter, including delivery.
        assertTrue(h.adapter.markRecovering(id, activeRev + 1L));
        RecoveryReport report = new RecoveryReport(3L, List.of(id), List.of(), List.of(), List.of());
        h.adapter.deliverRecover(id, report);
        assertTrue(h.driver.events.contains("recover"));
        assertEquals(TaskState.RECOVERING, h.driver.recoverContexts.get(0).view().state());
        long recoveringRev = h.service.find(id).orElseThrow().revision();
        assertTrue(h.adapter.markPaused(id, recoveringRev));
        assertEquals(TaskState.PAUSED, h.service.find(id).orElseThrow().state());
        assertNotNull(runningRev);
    }
}
