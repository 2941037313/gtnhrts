package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.IntentLogException;
import com.gtnhrts.rts.core.action.IntentReplay;
import com.gtnhrts.rts.core.action.JournalPhase;
import com.gtnhrts.rts.core.action.ReplayedInstruction;
import com.gtnhrts.rts.core.sched.TaskSchedulePort;
import com.gtnhrts.rts.core.sched.TurnOrder;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Startup-only single-writer recovery coordinator; never replays instructions or resumes AUTO. */
public final class RecoveryCoordinator {
    private static final Codec<RecoveryRecord> RECORD_CODEC = new RecoveryRecordCodec();
    private static final String RECORD_KIND = "recovery";
    private static final String RECORD_NAME = "state";

    private final TaskSchedulePort port;
    private final InstructionExecutor executor;
    private final ReservationLedger ledger;
    private final com.gtnhrts.rts.core.store.DataStore dataStore;
    private final RecoveryProbe probe;
    private final PlayerControl control;
    private final DiagnosticSink diagnostics;
    private final ScopeId playerScope;
    private final String sessionId;
    private final RecoveryAutoRunGate gate = new RecoveryAutoRunGate();
    private final Set<String> codes = new LinkedHashSet<>();
    private final List<InstructionId> unconfirmed = new ArrayList<>();
    private final Map<InstructionId, TaskId> instructionTasks = new LinkedHashMap<>();
    private final List<TaskId> nonTerminalOrder = new ArrayList<>();
    private final List<RecoveryTaskOutcome> outcomes = new ArrayList<>();
    private final Set<TaskId> preserveNeedsAttention = new LinkedHashSet<>();
    private RecoveryPhase phase = RecoveryPhase.INIT;
    private boolean completed;
    private RecoveryResult lastResult;
    private boolean inProgress;
    private long tick;
    private long worldRevision;
    private int dimension;
    private RecoveryReport report;
    private StoreHandle<RecoveryRecord> handle;
    private String expectedChecksum;

    public RecoveryCoordinator(TaskSchedulePort port, InstructionExecutor executor,
            ReservationLedger ledger, com.gtnhrts.rts.core.store.DataStore dataStore,
            RecoveryProbe probe, PlayerControl control, DiagnosticSink diagnostics,
            ScopeId playerScope, String sessionId) {
        this.port = Objects.requireNonNull(port, "port");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.dataStore = Objects.requireNonNull(dataStore, "dataStore");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.control = Objects.requireNonNull(control, "control");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.playerScope = Objects.requireNonNull(playerScope, "playerScope");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    public RecoveryAutoRunGate gate() { return gate; }
    public RecoveryResult lastResult() { return lastResult; }
    public RecoveryPhase phase() { return phase; }
    public boolean completed() { return completed; }

    public RecoveryResult recover() {
        if (lastResult != null) return lastResult;
        if (inProgress) throw new ReentryException("recovery is not reentrant");
        inProgress = true;
        gate.close();
        try {
            return run();
        } catch (Abort abort) {
            return failed(abort);
        } catch (ReentryException reentry) {
            throw reentry;
        } catch (RuntimeException unexpected) {
            addCode(RecoveryCodes.INCONSISTENT);
            return failed(new Abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.inconsistent", Map.of()));
        } finally {
            inProgress = false;
        }
    }

    private RecoveryResult run() {
        phase = RecoveryPhase.INIT;
        if (playerScope.kind() != ScopeKind.PLAYER) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.invalidScope", Map.of());
        }
        try {
            tick = probe.tick();
            worldRevision = probe.worldRevision();
            dimension = probe.dimension();
        } catch (ReentryException reentry) {
            throw reentry;
        } catch (RuntimeException failure) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.probeFailed", Map.of());
        }
        if (tick < 0L || worldRevision < 0L || dimension < 0) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.invalidProbe", Map.of());
        }
        try {
            control.requestPlayerOwnership(PlayerControl.Reason.RECOVERY, tick);
        } catch (RuntimeException failure) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.controlFailed", Map.of());
        }
        if (control.owner() == ControlOwner.AUTO) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.notPlayerOwned", Map.of());
        }
        if (executor.isBusy()) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.executorBusy", Map.of());
        }
        DataKey key = new DataKey(playerScope, dimension, RECORD_KIND, RECORD_NAME);
        try {
            handle = dataStore.handle(key, RECORD_CODEC);
            Optional<RecoveryRecord> loaded = handle.load();
            if (loaded.isPresent()) expectedChecksum = checksumOf(loaded.get());
        } catch (DataStoreException failure) {
            addCode(failure.code());
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.loadFailed",
                    Map.of("data.code", failure.code()));
        } catch (RuntimeException failure) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.loadFailed", Map.of());
        }
        phase = RecoveryPhase.MARK_RECOVERING;
        markRecovering();
        phase = RecoveryPhase.REPLAY_INTENTS;
        IntentReplay replay = null;
        try {
            replay = executor.replayJournal();
        } catch (IntentLogException failure) {
            String code = codeOr(failure.code(), RecoveryCodes.PERSISTENCE);
            addCode(code);
            addCode(RecoveryCodes.INCONSISTENT);
            throw new Abort(code, "rts.core.recovery.replayFailed", failure.fields());
        } catch (ReentryException reentry) {
            throw reentry;
        } catch (RuntimeException failure) {
            abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.replayFailed", Map.of());
        }
        phase = RecoveryPhase.RECONCILE;
        if (replay == null) abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.replayFailed", Map.of());
        reconcile(replay);
        phase = RecoveryPhase.REBUILD_LEDGER;
        boolean[] ledgerState = rebuildLedger();
        buildOutcomes(ledgerState[0], ledgerState[1]);
        if (!unconfirmed.isEmpty()) addCode(RecoveryCodes.UNCERTAIN);
        report = buildReport();
        phase = RecoveryPhase.PERSIST_PLAN;
        RecoveryRecord plan = record(RecoveryPhase.APPLY_TASKS, false);
        try {
            expectedChecksum = save(plan, expectedChecksum);
        } catch (DataStoreException failure) {
            addCode(failure.code());
            addCode(RecoveryCodes.PERSISTENCE);
            throw new Abort(RecoveryCodes.PERSISTENCE, "rts.core.recovery.planPersistFailed",
                    Map.of("data.code", failure.code()));
        }
        phase = RecoveryPhase.APPLY_TASKS;
        applyTasks(ledgerState[0], ledgerState[1]);
        phase = RecoveryPhase.DELIVER_RECOVER;
        deliverRecover();
        report = buildReport();
        phase = RecoveryPhase.PERSIST_DONE;
        RecoveryRecord done = record(RecoveryPhase.DONE, true);
        try {
            expectedChecksum = save(done, expectedChecksum);
        } catch (DataStoreException failure) {
            addCode(failure.code());
            addCode(RecoveryCodes.PERSISTENCE);
            report = buildReport();
        }
        gate.open();
        completed = true;
        phase = RecoveryPhase.DONE;
        lastResult = new RecoveryResult(true, RecoveryPhase.DONE, report, outcomes, "", "", Map.of());
        return lastResult;
    }

    private void markRecovering() {
        List<TaskView> views = port.snapshots();
        Map<TaskId, TaskView> byId = new LinkedHashMap<>();
        for (TaskView view : views) byId.put(view.id(), view);
        for (TaskId id : TurnOrder.flatten(port, views)) {
            TaskView view = byId.get(id);
            if (view == null || view.state().isTerminal()) continue;
            if (view.state() == com.gtnhrts.rts.api.core.TaskState.NEEDS_ATTENTION
                    && (view.failure() == null || !RecoveryCodes.UNCERTAIN.equals(view.failure().code()))) {
                preserveNeedsAttention.add(id);
            }
            if (view.state() != com.gtnhrts.rts.api.core.TaskState.RECOVERING) {
                boolean moved = port.markRecovering(id, view.revision());
                if (!moved) {
                    TaskView again = port.find(id).orElse(null);
                    if (again == null || again.state().isTerminal()) continue;
                    if (again.state() != com.gtnhrts.rts.api.core.TaskState.RECOVERING
                            && !port.markRecovering(id, again.revision())) {
                        abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.markRecoveringFailed", Map.of());
                    }
                }
            }
            TaskView now = port.find(id).orElse(null);
            if (now == null) abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.taskMissing", Map.of());
            if (now.state().isTerminal()) continue;
            if (now.state() != com.gtnhrts.rts.api.core.TaskState.RECOVERING) {
                abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.markRecoveringFailed", Map.of());
            }
            nonTerminalOrder.add(id);
        }
    }

    private void reconcile(IntentReplay replay) {
        for (ReplayedInstruction entry : replay.instructions()) {
            InstructionId id = entry.instruction().id();
            instructionTasks.put(id, entry.instruction().taskId());
            JournalPhase journalPhase = entry.phase();
            if (journalPhase == JournalPhase.TERMINAL) continue;
            try {
                if (journalPhase == JournalPhase.UNSENT) {
                    executor.cancelUnsent(entry, tick);
                    continue;
                }
                InstructionResult result = executor.reconcile(entry, tick);
                if (result == null || result.status() == InstructionStatus.UNCERTAIN
                        || !result.status().isConfirmed()) {
                    unconfirmed.add(id);
                }
            } catch (IntentLogException failure) {
                String code = codeOr(failure.code(), RecoveryCodes.PERSISTENCE);
                addCode(code);
                addCode(RecoveryCodes.INCONSISTENT);
                throw new Abort(code, "rts.core.recovery.reconcileLogFailed", failure.fields());
            } catch (ReentryException reentry) {
                throw reentry;
            } catch (RuntimeException failure) {
                abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.reconcileFailed", Map.of());
            }
        }
        for (InstructionId id : unconfirmed) {
            TaskId taskId = instructionTasks.get(id);
            if (taskId == null) continue;
            Optional<TaskView> view = port.find(taskId);
            if (view.isEmpty()) {
                addCode(RecoveryCodes.NOT_FOUND);
                addCode(RecoveryCodes.INCONSISTENT);
            }
        }
    }

    private boolean[] rebuildLedger() {
        boolean observationFailed = false;
        boolean ledgerFailed = false;
        try {
            List<StorageSnapshot> snapshots = probe.storageSnapshots();
            if (snapshots == null) {
                observationFailed = true;
                addCode(RecoveryCodes.RESOURCE_OBSERVATION);
                addCode(RecoveryCodes.INCONSISTENT);
            } else {
                for (StorageSnapshot snapshot : snapshots) {
                    if (snapshot == null || (snapshot.confidence() != Confidence.CONFIRMED
                            && snapshot.confidence() != Confidence.OBSERVED)) {
                        observationFailed = true;
                        addCode(RecoveryCodes.RESOURCE_OBSERVATION);
                        addCode(RecoveryCodes.INCONSISTENT);
                        if (snapshot != null) for (String code : snapshot.diagnosticCodes()) addCode(code);
                        continue;
                    }
                    try {
                        ledger.observe(snapshot);
                    } catch (ReservationDeniedException failure) {
                        observationFailed = true;
                        addCode(codeOr(failure.errorCode(), RecoveryCodes.RESOURCE_OBSERVATION));
                        addCode(RecoveryCodes.INCONSISTENT);
                    } catch (ReentryException reentry) {
                        throw reentry;
                    } catch (RuntimeException failure) {
                        observationFailed = true;
                        addCode(RecoveryCodes.RESOURCE_OBSERVATION);
                        addCode(RecoveryCodes.INCONSISTENT);
                    }
                }
            }
        } catch (ReentryException reentry) {
            throw reentry;
        } catch (RuntimeException failure) {
            observationFailed = true;
            addCode(RecoveryCodes.RESOURCE_OBSERVATION);
            addCode(RecoveryCodes.INCONSISTENT);
        }
        if (!observationFailed) {
            try {
                ledger.rebuild(tick);
            } catch (ReservationDeniedException failure) {
                ledgerFailed = true;
                addCode(codeOr(failure.errorCode(), RecoveryCodes.RESOURCE_REBUILD));
                addCode(RecoveryCodes.INCONSISTENT);
            } catch (ReentryException reentry) {
                throw reentry;
            } catch (RuntimeException failure) {
                ledgerFailed = true;
                addCode(RecoveryCodes.RESOURCE_REBUILD);
                addCode(RecoveryCodes.INCONSISTENT);
            }
        }
        return new boolean[] {observationFailed, ledgerFailed};
    }

    private void buildOutcomes(boolean observationFailed, boolean ledgerFailed) {
        Set<TaskId> needs = new LinkedHashSet<>();
        for (InstructionId id : unconfirmed) {
            TaskId taskId = instructionTasks.get(id);
            if (taskId != null) needs.add(taskId);
        }
        for (TaskId id : nonTerminalOrder) {
            boolean attention = observationFailed || ledgerFailed || needs.contains(id)
                    || preserveNeedsAttention.contains(id);
            outcomes.add(new RecoveryTaskOutcome(id, attention
                    ? RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION
                    : RecoveryTaskOutcome.Disposition.PAUSED));
        }
    }

    private void applyTasks(boolean observationFailed, boolean ledgerFailed) {
        for (RecoveryTaskOutcome outcome : List.copyOf(outcomes)) {
            TaskId id = outcome.taskId();
            TaskView view = port.find(id).orElse(null);
            if (view == null || view.state().isTerminal()) {
                abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.taskMissing", Map.of());
            }
            boolean applied;
            if (outcome.disposition() == RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION) {
                int count = 0;
                for (InstructionId instructionId : unconfirmed) {
                    if (id.equals(instructionTasks.get(instructionId))) count++;
                }
                String code = count > 0 ? RecoveryCodes.UNCERTAIN
                        : observationFailed ? RecoveryCodes.INCONSISTENT
                        : ledgerFailed ? RecoveryCodes.RESOURCE_REBUILD : RecoveryCodes.INCONSISTENT;
                TaskFailure failure = new TaskFailure(code, "rts.core.recovery.needsAttention",
                        Map.of("unconfirmed", Integer.toString(count)), false);
                applied = port.markNeedsAttention(id, view.revision(), failure);
                if (!applied) {
                    TaskView again = port.find(id).orElse(null);
                    applied = again != null && !again.state().isTerminal()
                            && port.markNeedsAttention(id, again.revision(), failure);
                }
            } else {
                applied = port.markPaused(id, view.revision());
                if (!applied) {
                    TaskView again = port.find(id).orElse(null);
                    applied = again != null && !again.state().isTerminal()
                            && port.markPaused(id, again.revision());
                }
            }
            if (!applied) abort(RecoveryCodes.INCONSISTENT, "rts.core.recovery.applyFailed", Map.of());
        }
    }

    private void deliverRecover() {
        RecoveryReport callbackReport = report;
        for (int index = 0; index < outcomes.size(); index++) {
            RecoveryTaskOutcome outcome = outcomes.get(index);
            TaskId id = outcome.taskId();
            try {
                port.deliverRecover(id, callbackReport);
            } catch (ReentryException reentry) {
                throw reentry;
            } catch (RuntimeException failure) {
                addCode(RecoveryCodes.INCONSISTENT);
                if (outcome.disposition() != RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION) {
                    TaskView view = port.find(id).orElse(null);
                    boolean moved = view != null && !view.state().isTerminal()
                            && port.markNeedsAttention(id, view.revision(),
                                    new TaskFailure(RecoveryCodes.INCONSISTENT,
                                            "rts.core.recovery.needsAttention", Map.of(), false));
                    if (moved) outcomes.set(index, new RecoveryTaskOutcome(id,
                            RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION));
                }
            }
        }
    }

    private RecoveryReport buildReport() {
        List<TaskId> pause = new ArrayList<>();
        List<TaskId> needs = new ArrayList<>();
        for (RecoveryTaskOutcome outcome : outcomes) {
            if (outcome.disposition() == RecoveryTaskOutcome.Disposition.PAUSED) pause.add(outcome.taskId());
            else needs.add(outcome.taskId());
        }
        return new RecoveryReport(tick, pause, needs, unconfirmed, diagnosticsSorted());
    }

    private RecoveryRecord record(RecoveryPhase phase, boolean done) {
        return new RecoveryRecord(1, tick, worldRevision, phase, done, outcomes, unconfirmed,
                diagnosticsSorted());
    }

    private RecoveryResult failed(Abort abort) {
        report = buildReport();
        completed = false;
        lastResult = new RecoveryResult(false, phase, report, outcomes, abort.code, abort.messageKey,
                abort.fields);
        return lastResult;
    }

    private void abort(String code, String messageKey, Map<String, String> fields) {
        addCode(code);
        throw new Abort(code, messageKey, fields);
    }

    private void addCode(String code) {
        if (code == null || code.isEmpty() || !codes.add(code)) return;
        Map<String, String> fields = Map.of("code", code);
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "core.recovery", code,
                    RecoveryCodes.INCONSISTENT.equals(code) || RecoveryCodes.PERSISTENCE.equals(code)
                            ? Severity.ERROR : Severity.WARN,
                    "recovery", sessionId, fields, null, null));
        } catch (RuntimeException ignored) { }
    }

    private List<String> diagnosticsSorted() {
        List<String> sorted = new ArrayList<>(codes);
        sorted.sort(Comparator.comparingInt(RecoveryCoordinator::rank));
        return List.copyOf(sorted);
    }

    private static int rank(String code) {
        return switch (code) {
            case RecoveryCodes.INCONSISTENT -> 0;
            case RecoveryCodes.PERSISTENCE -> 1;
            case RecoveryCodes.UNCERTAIN -> 2;
            case RecoveryCodes.KIND_UNREGISTERED -> 3;
            case RecoveryCodes.NOT_FOUND -> 4;
            default -> code.startsWith("RTS-RES-") ? 5 : code.startsWith("RTS-DATA-") ? 6 : 7;
        };
    }

    private String save(RecoveryRecord value, String expected) {
        String checksum = handle.save(value, expected);
        if (checksum == null || checksum.isEmpty()) {
            throw new DataStoreException("RTS-DATA-004", "rts.core.recovery.saveNoChecksum", Map.of());
        }
        return checksum;
    }

    private String checksumOf(RecoveryRecord value) {
        String scopeText = ScopeKey.of(playerScope).value();
        byte[] encoded = EnvelopeCodec.encode(RECORD_CODEC, RECORD_KIND, scopeText, value,
                "1970-01-01T00:00:00Z");
        return EnvelopeCodec.decode(encoded, RECORD_CODEC, RECORD_KIND, scopeText).checksum();
    }

    private static String codeOr(String code, String fallback) {
        return code == null || code.isEmpty() ? fallback : code;
    }

    private static final class Abort extends RuntimeException {
        final String code;
        final String messageKey;
        final Map<String, String> fields;
        final RecoveryPhase phase;
        Abort(String code, String messageKey, Map<String, String> fields) {
            super(code);
            this.code = code;
            this.messageKey = messageKey;
            this.fields = Map.copyOf(fields);
            this.phase = null;
        }
        private Abort withPhase(RecoveryPhase value) {
            return new Abort(this, value);
        }
        private Abort(Abort source, RecoveryPhase value) {
            super(source.code);
            this.code = source.code;
            this.messageKey = source.messageKey;
            this.fields = source.fields;
            this.phase = value;
        }
    }

    private static final class ReentryException extends IllegalStateException {
        ReentryException(String message) { super(message); }
    }
}
