package com.gtnhrts.rts.test.core.recovery;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.ledger.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.core.action.*;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.recovery.*;
import com.gtnhrts.rts.core.recovery.RecoveryResult;
import com.gtnhrts.rts.core.sched.InstructionAdmission;
import com.gtnhrts.rts.core.sched.TaskSchedulePort;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.core.task.testkit.RecordingSink;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RecoverySequenceTest {
    static final class Harness {
        final FakePort port = new FakePort();
        final MemoryLog log = new MemoryLog();
        final TestHandler handler = new TestHandler();
        final FakeLedger ledger = new FakeLedger();
        final FakeDataStore store = new FakeDataStore();
        final FakeProbe probe = new FakeProbe();
        final ControlStateMachine control = new ControlStateMachine(0L);
        final RecordingSink sink = new RecordingSink();
        final MarkerServices services = new MarkerServices();
        final InstructionExecutor executor;
        final RecoveryCoordinator coordinator;
        long instSeq;
        Harness() {
            InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
            registry.register(handler);
            executor = new InstructionExecutor(registry, log, services, sink);
            coordinator = newCoordinator();
        }
        RecoveryCoordinator newCoordinator() {
            return new RecoveryCoordinator(port, executor, ledger, store, probe, control, sink,
                    ScopeId.solo("recovery-test").player(UUID.fromString("00000000-0000-0000-0000-000000000001")),
                    "recovery-session");
        }
        Instruction instruction(TaskId taskId) {
            return new Instruction(InstructionId.of(new UUID(0L, 10_000L + (++instSeq))), taskId,
                    "rts.test.act", Map.of(), InstructionPolicy.query(5));
        }
        InstructionId seedUnsent(TaskId taskId) {
            Instruction i = instruction(taskId);
            log.append(IntentRecord.intent(0L, i, 2L, 10L));
            return i.id();
        }
        InstructionId seedDispatched(TaskId taskId) {
            Instruction i = instruction(taskId);
            IntentRecord intent = log.append(IntentRecord.intent(0L, i, 2L, 10L));
            log.append(IntentRecord.dispatch(0L, intent, 10L, 10L));
            return i.id();
        }
        InstructionId seedUncertain(TaskId taskId) {
            Instruction i = instruction(taskId);
            IntentRecord intent = log.append(IntentRecord.intent(0L, i, 2L, 10L));
            log.append(IntentRecord.dispatch(0L, intent, 10L, 10L));
            InstructionResult uncertain = InstructionResult.terminal(i.id(), InstructionStatus.UNCERTAIN,
                    "RTS-CORE-009", "rts.core.recovery.testUncertain", Map.of("test", "uncertain"), 10L);
            log.append(IntentRecord.result(0L, intent, uncertain, 10L));
            return i.id();
        }
    }

    static final class MarkerServices implements RtsServices {
        @Override public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
        @Override public <T> T require(Class<T> type) { throw new IllegalStateException("missing"); }
        @Override public boolean has(Class<?> type) { return false; }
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

    static final class TestHandler implements InstructionHandler {
        int beginCalls;
        int tickCalls;
        int reconcileCalls;
        final Map<TaskId, InstructionStatus> byTask = new HashMap<>();
        RuntimeException reconcileFailure;
        @Override public String kind() { return "rts.test.act"; }
        @Override public InstructionResult begin(InstructionContext c, Instruction i) {
            beginCalls++;
            return InstructionResult.running(i.id(), "rts.core.recovery.testRunning", c.tick());
        }
        @Override public InstructionResult tick(InstructionContext c) {
            tickCalls++;
            return InstructionResult.running(c.instructionId(), "rts.core.recovery.testRunning", c.tick());
        }
        @Override public InstructionResult reconcile(InstructionContext c, Instruction i) {
            reconcileCalls++;
            if (reconcileFailure != null) throw reconcileFailure;
            InstructionStatus status = byTask.getOrDefault(i.taskId(), InstructionStatus.COMPLETED);
            if (status == InstructionStatus.UNCERTAIN) {
                return InstructionResult.terminal(i.id(), status, "RTS-CORE-009",
                        "rts.core.recovery.testUncertain", Map.of("test", "uncertain"), c.tick());
            }
            if (status == InstructionStatus.FAILED) {
                return InstructionResult.terminal(i.id(), status, "RTS-CORE-012",
                        "rts.core.recovery.testFailed", Map.of("test", "failed"), c.tick());
            }
            return InstructionResult.terminal(i.id(), InstructionStatus.COMPLETED, "", "",
                    Map.of("test", "confirmed"), c.tick());
        }
    }

    static final class FakePort implements TaskSchedulePort {
        final List<TaskId> order = new ArrayList<>();
        final Map<TaskId, TaskView> views = new LinkedHashMap<>();
        final List<String> events = new ArrayList<>();
        final Map<TaskId, RuntimeException> deliverFailures = new HashMap<>();
        Runnable deliverHook;
        long seq;
        TaskId add(TaskState state, long revision) {
            TaskId id = TaskId.of(new UUID(0L, ++seq));
            TaskSpec spec = new TaskSpec(TaskKind.of("rts.test.recovery"), "rts.test.recovery", null, Map.of());
            views.put(id, new TaskView(id, spec, state, new TaskProgress(0, 0, ""), revision,
                    null, List.of(), null));
            order.add(id);
            return id;
        }
        TaskView get(TaskId id) { return views.get(id); }
        private void put(TaskView v, TaskState state, long revision, TaskFailure failure, InstructionId active) {
            views.put(v.id(), new TaskView(v.id(), v.spec(), state, v.progress(), revision,
                    failure, v.children(), active));
        }
        @Override public Optional<TaskView> find(TaskId id) { return Optional.ofNullable(views.get(id)); }
        @Override public List<TaskView> snapshots() {
            List<TaskView> out = new ArrayList<>();
            for (TaskId id : order) if (views.containsKey(id)) out.add(views.get(id));
            return List.copyOf(out);
        }
        @Override public TaskGroup rootGroup() { return new TaskGroup(null, List.copyOf(order), 0L); }
        @Override public TaskGroup group(TaskId parentId) { return new TaskGroup(parentId, List.of(), 0L); }
        @Override public TaskDriver driverFor(TaskKind kind) { return null; }
        @Override public TaskContext bindContext(TaskId id, long tick, InstructionAdmission admission) {
            throw new UnsupportedOperationException();
        }
        @Override public Optional<WaitInfo> waitInfo(TaskId id) { return Optional.empty(); }
        @Override public boolean markRunning(TaskId id, long rev) { return false; }
        @Override public boolean markWaitingWoken(TaskId id, long rev) { return false; }
        @Override public boolean markRecovering(TaskId id, long rev) {
            TaskView v = views.get(id);
            if (v == null || v.revision() != rev || v.state().isTerminal()
                    || v.state() == TaskState.RECOVERING) return false;
            put(v, TaskState.RECOVERING, rev + 1L, null, null);
            events.add("recover:" + id);
            return true;
        }
        @Override public boolean markPaused(TaskId id, long rev) {
            TaskView v = views.get(id);
            if (v == null || v.revision() != rev) return false;
            TaskState s = v.state();
            if (s != TaskState.READY && s != TaskState.RUNNING && s != TaskState.WAITING
                    && s != TaskState.RECOVERING) return false;
            put(v, TaskState.PAUSED, rev + 1L, null, null);
            events.add("pause:" + id);
            return true;
        }
        @Override public boolean markNeedsAttention(TaskId id, long rev, TaskFailure failure) {
            TaskView v = views.get(id);
            if (v == null || v.revision() != rev || failure == null) return false;
            TaskState s = v.state();
            if (s != TaskState.RUNNING && s != TaskState.WAITING && s != TaskState.PAUSED
                    && s != TaskState.RECOVERING) return false;
            put(v, TaskState.NEEDS_ATTENTION, rev + 1L, failure, s == TaskState.RECOVERING ? null : v.activeInstruction());
            events.add("attention:" + id);
            return true;
        }
        @Override public void deliverRecover(TaskId id, RecoveryReport report) {
            TaskView v = views.get(id);
            if (v == null) return;
            if (v.state() == TaskState.RECOVERING || v.state() == TaskState.PAUSED
                    || v.state() == TaskState.NEEDS_ATTENTION) {
                if (deliverHook != null) deliverHook.run();
                events.add("deliver:" + id);
                RuntimeException failure = deliverFailures.get(id);
                if (failure != null) throw failure;
            }
        }
    }

    static final class FakeLedger implements ReservationLedger {
        final List<String> events = new ArrayList<>();
        RuntimeException observeFailure;
        RuntimeException rebuildFailure;
        @Override public void observe(StorageSnapshot snapshot) {
            events.add("observe");
            if (observeFailure != null) throw observeFailure;
        }
        @Override public void rebuild(long tick) {
            events.add("rebuild");
            if (rebuildFailure != null) throw rebuildFailure;
        }
        @Override public Reservation reserve(ReservationRequest request, long tick) { throw new UnsupportedOperationException(); }
        @Override public Reservation markLoaded(ReservationId id, long amount, long tick) { throw new UnsupportedOperationException(); }
        @Override public Reservation confirm(ReservationId id, long amount, long tick) { throw new UnsupportedOperationException(); }
        @Override public Reservation release(ReservationId id, long amount, String reasonKey, long tick) { throw new UnsupportedOperationException(); }
        @Override public Reservation markLost(ReservationId id, long amount, String reasonKey, long tick) { throw new UnsupportedOperationException(); }
        @Override public long available(ResourceKey key, MatchMode match, long tick) { return 0L; }
        @Override public Optional<Reservation> findReservation(ReservationId id) { return Optional.empty(); }
        @Override public List<Reservation> reservations(TaskId taskId) { return List.of(); }
        @Override public void noteInFlight(InstructionId instructionId, ResourceKey key, long amount, long tick) { }
        @Override public void clearInFlight(InstructionId instructionId, long tick) { }
        @Override public SupplyClaim createClaim(TaskId p, TaskId c, ResourceKey k, long a, long t) { throw new UnsupportedOperationException(); }
        @Override public SupplyClaim deliverClaim(ReservationId id, long a, StorageId s, long t) { throw new UnsupportedOperationException(); }
        @Override public SupplyClaim consumeClaim(ReservationId id, long a, long t) { throw new UnsupportedOperationException(); }
        @Override public SupplyClaim releaseClaim(ReservationId id, long a, String r, long t) { throw new UnsupportedOperationException(); }
        @Override public SupplyClaim loseClaim(ReservationId id, long a, String r, long t) { throw new UnsupportedOperationException(); }
        @Override public Optional<SupplyClaim> findClaim(ReservationId id) { return Optional.empty(); }
        @Override public List<SupplyClaim> claimsOfParent(TaskId parentTaskId) { return List.of(); }
    }

    static final class FakeProbe implements RecoveryProbe {
        int dimension = 0;
        long tick = 10L;
        long worldRevision = 7L;
        List<StorageSnapshot> snapshots = List.of();
        RuntimeException tickFailure;
        RuntimeException snapshotsFailure;
        Runnable onTick;
        @Override public int dimension() { return dimension; }
        @Override public long tick() {
            if (onTick != null) { Runnable r = onTick; onTick = null; r.run(); }
            if (tickFailure != null) throw tickFailure;
            return tick;
        }
        @Override public long worldRevision() { return worldRevision; }
        @Override public List<StorageSnapshot> storageSnapshots() {
            if (snapshotsFailure != null) throw snapshotsFailure;
            return snapshots;
        }
    }

    static final class FakeDataStore implements DataStore {
        RecoveryRecord record;
        String checksum;
        int loads;
        int saves;
        final Deque<DataStoreException> loadFailures = new ArrayDeque<>();
        final Deque<DataStoreException> saveFailures = new ArrayDeque<>();
        @Override public <T> StoreHandle<T> handle(DataKey key, Codec<T> codec) {
            return new StoreHandle<T>() {
                @Override public Optional<T> load() {
                    loads++;
                    if (!loadFailures.isEmpty()) throw loadFailures.removeFirst();
                    @SuppressWarnings("unchecked") T value = (T) record;
                    return Optional.ofNullable(value);
                }
                @Override public String save(T value, String expectedChecksum) {
                    saves++;
                    if (!saveFailures.isEmpty()) throw saveFailures.removeFirst();
                    @SuppressWarnings("unchecked") RecoveryRecord stored = (RecoveryRecord) value;
                    record = stored;
                    checksum = "cs-" + saves;
                    return checksum;
                }
                @Override public Backup backup(String reason) { return null; }
                @Override public void delete(String expectedChecksum) { }
                @Override public void close() { }
            };
        }
        @Override public List<DataKey> list(ScopeId scope, int dimension, String kind) { return List.of(); }
        @Override public <T> ReadOnlyHandle<T> importReadOnly(DataKey key, Codec<T> codec) { return null; }
        @Override public List<Backup> backups(DataKey key) { return List.of(); }
        @Override public com.gtnhrts.rts.core.store.RecoveryResult recover(DataKey key, RecoveryAction action, Backup backup) { return null; }
        @Override public StoreBatch batch(ScopeId scope) { return null; }
        @Override public void recoverJournal() { }
    }

    @Test
    void reloadedNonTerminalTasksBecomePausedAndTerminalTasksAreUntouched() {
        Harness h = new Harness();
        TaskId ready = h.port.add(TaskState.READY, 2L);
        TaskId waiting = h.port.add(TaskState.WAITING, 3L);
        TaskId completed = h.port.add(TaskState.COMPLETED, 5L);
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed(), () -> result.toString());
        assertEquals(RecoveryPhase.DONE, result.phase());
        assertEquals(List.of(ready, waiting), result.report().tasksToPause());
        assertTrue(result.report().tasksNeedingAttention().isEmpty());
        assertEquals(TaskState.PAUSED, h.port.get(ready).state());
        assertEquals(TaskState.PAUSED, h.port.get(waiting).state());
        assertEquals(TaskState.COMPLETED, h.port.get(completed).state());
        assertEquals(5L, h.port.get(completed).revision());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertTrue(h.coordinator.gate().allowsAutoRun());
        assertEquals(RecoveryPhase.DONE, h.store.record.phase());
        assertTrue(h.store.record.completed());
        assertEquals(List.of("recover:" + ready, "recover:" + waiting,
                "pause:" + ready, "pause:" + waiting,
                "deliver:" + ready, "deliver:" + waiting), h.port.events);
        assertTrue(h.sink.events().isEmpty());
    }

    @Test
    void unsentIntentIsCancelledWithoutCallingHandlerAndTaskIsPaused() {
        Harness h = new Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        InstructionId instructionId = h.seedUnsent(id);
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertEquals(TaskState.PAUSED, h.port.get(id).state());
        assertEquals(0, h.handler.beginCalls);
        assertEquals(0, h.handler.tickCalls);
        assertEquals(0, h.handler.reconcileCalls);
        IntentReplay replay = h.executor.replayJournal();
        ReplayedInstruction entry = replay.instructions().stream()
                .filter(e -> e.instruction().id().equals(instructionId)).findFirst().orElseThrow();
        assertEquals(JournalPhase.TERMINAL, entry.phase());
        assertEquals(InstructionStatus.CANCELLED, entry.lastResult().status());
        assertFalse(entry.lastResult().evidence().isEmpty());
        assertTrue(result.report().unconfirmedInstructions().isEmpty());
    }

    @Test
    void dispatchedConfirmedPausesAndUncertainNeedsAttentionWhileLedgerObservesThenRebuilds() {
        Harness h = new Harness();
        TaskId confirmed = h.port.add(TaskState.READY, 2L);
        TaskId uncertain = h.port.add(TaskState.READY, 2L);
        h.handler.byTask.put(uncertain, InstructionStatus.UNCERTAIN);
        InstructionId uncertainId = h.seedUncertain(uncertain);
        h.probe.snapshots = List.of(new StorageSnapshot(new StorageId("chest-1"), 10L, 7L,
                Source.CONTAINER, Confidence.CONFIRMED, List.of(), List.of()));
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed(), () -> result.toString());
        assertEquals(List.of(confirmed), result.report().tasksToPause());
        assertEquals(List.of(uncertain), result.report().tasksNeedingAttention());
        assertEquals(List.of(uncertainId), result.report().unconfirmedInstructions());
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-009"));
        assertEquals(TaskState.PAUSED, h.port.get(confirmed).state());
        TaskView needs = h.port.get(uncertain);
        assertEquals(TaskState.NEEDS_ATTENTION, needs.state());
        assertEquals("RTS-CORE-009", needs.failure().code());
        assertEquals("rts.core.recovery.needsAttention", needs.failure().messageKey());
        assertEquals(List.of("observe", "rebuild"), h.ledger.events);
        assertEquals(0, h.handler.beginCalls);
        assertEquals(0, h.handler.tickCalls);
        assertEquals(1, h.handler.reconcileCalls);
    }

    @Test
    void autoRunGateStaysClosedDuringEveryDeliveryAndNoTaskBecomesReadyOrRunning() {
        Harness h = new Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        List<Boolean> during = new ArrayList<>();
        h.port.deliverHook = () -> during.add(h.coordinator.gate().allowsAutoRun());
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertEquals(List.of(false), during);
        assertTrue(h.coordinator.gate().allowsAutoRun());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertNotEquals(ControlOwner.AUTO, h.control.owner());
        assertEquals(TaskState.PAUSED, h.port.get(id).state());
    }
}
