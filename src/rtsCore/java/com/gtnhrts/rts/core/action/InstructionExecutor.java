package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Single-threaded (@MainThread) instruction lifecycle authority. Durable intent is appended before
 * any handler call; terminal delivery happens only after the RESULT record is persisted.
 */
public final class InstructionExecutor {

    private static final String RUNNING_KEY = "rts.core.action.running";
    private static final String HANDLER_EXCEPTION_KEY = "rts.core.action.uncertain.handlerException";
    private static final String TIMEOUT_KEY = "rts.core.action.uncertain.timeout";
    private static final String INVALID_RESULT_KEY = "rts.core.action.uncertain.invalidResult";
    private static final String MISMATCH_KEY = "rts.core.action.result.mismatch";
    private static final String RECONCILE_FAILED_KEY = "rts.core.action.reconcile.failed";
    private static final String RECONCILE_UNAVAILABLE_KEY = "rts.core.action.reconcile.handlerUnavailable";
    private static final String CANCELLED_UNSENT_KEY = "rts.core.action.cancelled.unsent";
    private static final String LOG_APPEND_KEY = "rts.core.action.log.append";
    private static final String CODE_PATTERN = "RTS-[A-Z][A-Z0-9]*-[0-9]{3}";

    private final InstructionHandlerRegistry registry;
    private final IntentLog intentLog;
    private final RtsServices services;
    private final DiagnosticSink diagnostics;
    private final Set<InstructionId> usedIds = new LinkedHashSet<>();

    private State state = State.IDLE;
    private Instruction instruction;
    private long taskRevision;
    private InstructionHandler handler;
    private long startedAtTick;
    private long deadlineAtTick;
    private long currentTick;
    private boolean cancelRequested;
    private AbortCause cancelCause;
    private Context context;
    private IntentRecord intentRecord;
    private InstructionResult pendingResult;

    public InstructionExecutor(
            InstructionHandlerRegistry registry,
            IntentLog intentLog,
            RtsServices services,
            DiagnosticSink diagnostics) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.intentLog = Objects.requireNonNull(intentLog, "intentLog");
        this.services = Objects.requireNonNull(services, "services");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    /** Main-thread preflight; empty string means the instruction can be accepted. Never writes. */
    public String precheck(Instruction candidate) {
        Objects.requireNonNull(candidate, "instruction");
        if (state != State.IDLE) {
            return ActionCodes.IN_FLIGHT;
        }
        if (registry.find(candidate.kind()).isEmpty()) {
            return ActionCodes.HANDLER_REGISTRATION;
        }
        if (usedIds.contains(candidate.id()) || journalContains(candidate.id())) {
            return ActionCodes.DUPLICATE_INSTRUCTION;
        }
        return "";
    }

    /** Persists INTENT then DISPATCH, then invokes handler.begin exactly once. */
    public InstructionResult begin(Instruction candidate, long candidateTaskRevision, long tick) {
        Objects.requireNonNull(candidate, "instruction");
        if (candidateTaskRevision < 0 || tick < 0) {
            throw new IllegalArgumentException("taskRevision and tick must be >= 0");
        }
        String preflight = precheck(candidate);
        if (!preflight.isEmpty()) {
            throw new IllegalStateException("instruction precheck failed: " + preflight);
        }
        InstructionHandler selected = registry.find(candidate.kind()).orElseThrow();
        IntentRecord persistedIntent;
        try {
            persistedIntent = intentLog.append(
                    IntentRecord.intent(0L, candidate, candidateTaskRevision, tick));
        } catch (RuntimeException failure) {
            throw logFailure(failure);
        }
        usedIds.add(candidate.id());
        try {
            intentLog.append(IntentRecord.dispatch(0L, persistedIntent, tick, tick));
        } catch (RuntimeException failure) {
            throw logFailure(failure);
        }

        this.instruction = candidate;
        this.taskRevision = candidateTaskRevision;
        this.handler = selected;
        this.startedAtTick = tick;
        this.deadlineAtTick = saturatedAdd(tick, candidate.policy().timeoutTicks());
        this.currentTick = tick;
        this.cancelRequested = false;
        this.cancelCause = null;
        this.pendingResult = null;
        this.intentRecord = persistedIntent;
        this.context = new Context(candidate, tick);
        this.state = State.RUN;

        InstructionResult result;
        try {
            result = selected.begin(context, candidate);
        } catch (RuntimeException failure) {
            result = handlerFailure(failure);
        }
        return handleLiveResult(result, tick, false, true);
    }

    /** Advances the one in-flight instruction, retries pending RESULT persistence, or enforces timeout. */
    public InstructionResult tick(long tick) {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        if (state == State.IDLE) {
            throw new IllegalStateException("no instruction in flight");
        }
        if (state == State.PENDING_RESULT) {
            return persistTerminal(pendingResult, tick);
        }
        if (tick < startedAtTick) {
            throw new IllegalArgumentException("tick must not precede the start tick");
        }
        currentTick = tick;
        context.tick = tick;
        boolean timeoutWindow = tick >= deadlineAtTick;
        if (timeoutWindow && !cancelRequested) {
            cancelRequested = true;
            cancelCause = AbortCause.TIMEOUT;
        } else if (timeoutWindow && cancelCause != AbortCause.TIMEOUT) {
            cancelCause = AbortCause.TIMEOUT;
        }
        InstructionResult result;
        try {
            result = handler.tick(context);
        } catch (RuntimeException failure) {
            result = handlerFailure(failure);
        }
        return handleLiveResult(result, tick, timeoutWindow, false);
    }

    /** Marks the in-flight instruction for cooperative cancellation; a higher-priority cause wins. */
    public void requestCancel(AbortCause cause) {
        Objects.requireNonNull(cause, "cause");
        if (state != State.RUN) {
            return;
        }
        if (!cancelRequested || cause.outranks(cancelCause)) {
            cancelRequested = true;
            cancelCause = cause;
        }
    }

    public boolean isBusy() {
        return state != State.IDLE;
    }

    public Optional<InFlightView> inFlight() {
        if (state == State.IDLE) {
            return Optional.empty();
        }
        return Optional.of(new InFlightView(instruction.id(), instruction.taskId(), taskRevision,
                instruction.kind(), startedAtTick, deadlineAtTick, cancelRequested, cancelCause,
                state == State.PENDING_RESULT));
    }

    /** Read-only replay of the durable journal; never calls a handler. */
    public IntentReplay replayJournal() {
        try {
            return IntentReplay.of(intentLog.replay());
        } catch (RuntimeException failure) {
            throw logFailure(failure);
        }
    }

    /** Read-only reconciliation of a possibly sent instruction; never calls begin or tick. */
    public InstructionResult reconcile(ReplayedInstruction replayed, long tick) {
        Objects.requireNonNull(replayed, "replayed");
        requireRecovery(tick);
        ReplayedInstruction current = latest(replayed.instruction().id());
        if (current.phase() == JournalPhase.TERMINAL) {
            return current.lastResult();
        }
        if (current.phase() == JournalPhase.UNSENT) {
            throw new IllegalArgumentException("UNSENT instructions are closed with cancelUnsent");
        }
        Instruction currentInstruction = current.instruction();
        Optional<InstructionHandler> found = registry.find(currentInstruction.kind());
        if (found.isEmpty()) {
            InstructionResult unavailable = recoveryUncertain(currentInstruction,
                    ActionCodes.HANDLER_REGISTRATION, RECONCILE_UNAVAILABLE_KEY,
                    evidence(currentInstruction, "handlerUnavailable"), tick);
            emit(ActionCodes.HANDLER_REGISTRATION, Severity.WARN, RECONCILE_UNAVAILABLE_KEY,
                    diagnosticFields(currentInstruction, "handlerUnavailable", null));
            return recordRecoveryOutcome(current, unavailable, tick);
        }
        Context recoveryContext = new Context(currentInstruction, tick);
        InstructionResult observed;
        try {
            observed = found.get().reconcile(recoveryContext, currentInstruction);
        } catch (RuntimeException failure) {
            InstructionResult invalid = recoveryFailure(currentInstruction, "handlerException", failure, tick);
            emit(ActionCodes.RECONCILE_FAILED, Severity.WARN, RECONCILE_FAILED_KEY,
                    diagnosticFields(currentInstruction, "handlerException", failure));
            return retainOrRecord(current, invalid, tick);
        }
        long minimumObserved = current.lastResult() == null
                ? 0L : current.lastResult().observedAtTick();
        if (observed == null || !observed.instructionId().equals(currentInstruction.id())) {
            InstructionResult invalid = recoveryFailure(currentInstruction, "invalidResult", null, tick);
            emit(ActionCodes.RECONCILE_FAILED, Severity.WARN, RECONCILE_FAILED_KEY,
                    diagnosticFields(currentInstruction, "invalidResult", null));
            return retainOrRecord(current, invalid, tick);
        }
        if (observed.status() == InstructionStatus.RUN) {
            InstructionResult invalid = recoveryFailure(currentInstruction, "nonTerminal", null, tick);
            emit(ActionCodes.RECONCILE_FAILED, Severity.WARN, RECONCILE_FAILED_KEY,
                    diagnosticFields(currentInstruction, "nonTerminal", null));
            return retainOrRecord(current, invalid, tick);
        }
        if (!validTerminal(observed, minimumObserved)) {
            InstructionResult invalid = recoveryFailure(currentInstruction, "invalidTerminal", null, tick);
            emit(ActionCodes.RECONCILE_FAILED, Severity.WARN, RECONCILE_FAILED_KEY,
                    diagnosticFields(currentInstruction, "invalidTerminal", null));
            return retainOrRecord(current, invalid, tick);
        }
        if (observed.status() == InstructionStatus.UNCERTAIN) {
            if (current.phase() == JournalPhase.UNCERTAIN) {
                if (observed.equals(current.lastResult())) {
                    return current.lastResult();
                }
                InstructionResult different = recoveryFailure(
                        currentInstruction, "differentUncertain", null, tick);
                emit(ActionCodes.RECONCILE_FAILED, Severity.WARN, RECONCILE_FAILED_KEY,
                        diagnosticFields(currentInstruction, "differentUncertain", null));
                return different;
            }
            return appendRecovery(current, observed, tick);
        }
        // Confirmed terminal: DISPATCHED closes directly; UNCERTAIN receives its single correction.
        return appendRecovery(current, observed, tick);
    }

    /** Closes an INTENT-only instruction as CANCELLED without invoking any handler. */
    public InstructionResult cancelUnsent(ReplayedInstruction replayed, long tick) {
        Objects.requireNonNull(replayed, "replayed");
        requireRecovery(tick);
        ReplayedInstruction current = latest(replayed.instruction().id());
        if (current.phase() == JournalPhase.TERMINAL || current.phase() == JournalPhase.UNCERTAIN) {
            return current.lastResult();
        }
        if (current.phase() != JournalPhase.UNSENT) {
            throw new IllegalArgumentException("only UNSENT instructions may be cancelled as unsent");
        }
        Instruction currentInstruction = current.instruction();
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", currentInstruction.kind());
        proof.put("reason", "intentOnly");
        InstructionResult cancelled = InstructionResult.terminal(currentInstruction.id(),
                InstructionStatus.CANCELLED, "", CANCELLED_UNSENT_KEY, proof, tick);
        return appendRecovery(current, cancelled, tick);
    }

    private InstructionResult handleLiveResult(
            InstructionResult result, long tick, boolean timeoutWindow, boolean fromBegin) {
        if (result == null) {
            if (timeoutWindow) {
                return finishTerminal(timeoutUncertain(null), tick);
            }
            return finishTerminal(invalidResult("nullResult"), tick);
        }
        if (!result.instructionId().equals(instruction.id())) {
            if (fromBegin) {
                return finishTerminal(mismatchUncertain(result), tick);
            }
            emit(ActionCodes.RESULT_MISMATCH, Severity.WARN, MISMATCH_KEY,
                    mismatchFields(result.instructionId()));
            if (timeoutWindow) {
                return finishTerminal(timeoutUncertain(null), tick);
            }
            return InstructionResult.running(instruction.id(), RUNNING_KEY, tick);
        }
        if (result.observedAtTick() < startedAtTick) {
            if (timeoutWindow) {
                return finishTerminal(timeoutUncertain(result), tick);
            }
            return finishTerminal(invalidResult("staleObservedTick"), tick);
        }
        if (result.status() == InstructionStatus.RUN) {
            if (timeoutWindow) {
                return finishTerminal(timeoutUncertain(result), tick);
            }
            if (!validEvidence(result.evidence(), false)) {
                return finishTerminal(invalidResult("invalidEvidence"), tick);
            }
            if (!result.evidence().isEmpty()) {
                try {
                    intentLog.append(IntentRecord.receipt(0L, intentRecord, result, tick));
                } catch (RuntimeException failure) {
                    throw logFailure(failure);
                }
            }
            return result;
        }
        if (!validTerminal(result, startedAtTick)) {
            if (timeoutWindow) {
                return finishTerminal(timeoutUncertain(result), tick);
            }
            return finishTerminal(invalidResult("invalidTerminal"), tick);
        }
        if (timeoutWindow && !result.status().isConfirmed()) {
            return finishTerminal(timeoutUncertain(result), tick);
        }
        return finishTerminal(result, tick);
    }

    private InstructionResult finishTerminal(InstructionResult result, long tick) {
        try {
            intentLog.append(resultRecord(instruction, taskRevision, result, tick));
        } catch (RuntimeException failure) {
            pendingResult = result;
            state = State.PENDING_RESULT;
            throw logFailure(failure);
        }
        release();
        return result;
    }

    private InstructionResult persistTerminal(InstructionResult result, long tick) {
        try {
            intentLog.append(resultRecord(instruction, taskRevision, result, tick));
        } catch (RuntimeException failure) {
            throw logFailure(failure);
        }
        release();
        return result;
    }

    private static IntentRecord resultRecord(
            Instruction instruction, long taskRevision, InstructionResult result, long recordedAtTick) {
        return new IntentRecord(IntentRecord.FORMAT_VERSION, 0L, IntentRecordKind.RESULT,
                instruction.id(), instruction.taskId(), taskRevision, instruction.kind(), null, null,
                result.status(), result.code(), result.messageKey(), result.evidence(),
                result.observedAtTick(), recordedAtTick);
    }

    private void release() {
        if (context != null) {
            context.clearState();
        }
        state = State.IDLE;
        instruction = null;
        handler = null;
        context = null;
        intentRecord = null;
        pendingResult = null;
        cancelRequested = false;
        cancelCause = null;
    }

    private void requireRecovery(long tick) {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        if (isBusy()) {
            throw new IllegalStateException("recovery is unavailable while an instruction is in flight");
        }
    }

    private ReplayedInstruction latest(InstructionId id) {
        IntentReplay replay = replayJournal();
        for (ReplayedInstruction candidate : replay.instructions()) {
            if (candidate.instruction().id().equals(id)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("instruction is not present in the journal");
    }

    private InstructionResult retainOrRecord(
            ReplayedInstruction current, InstructionResult synthesized, long tick) {
        if (current.phase() == JournalPhase.UNCERTAIN) {
            return synthesized;
        }
        return appendRecovery(current, synthesized, tick);
    }

    private InstructionResult recordRecoveryOutcome(
            ReplayedInstruction current, InstructionResult result, long tick) {
        if (current.phase() == JournalPhase.UNCERTAIN) {
            return result;
        }
        return appendRecovery(current, result, tick);
    }

    private InstructionResult appendRecovery(
            ReplayedInstruction current, InstructionResult result, long tick) {
        try {
            intentLog.append(resultRecord(current.instruction(), current.taskRevision(), result, tick));
        } catch (RuntimeException failure) {
            throw logFailure(failure);
        }
        return result;
    }

    private boolean journalContains(InstructionId id) {
        List<IntentRecord> records;
        try {
            records = intentLog.replay();
        } catch (RuntimeException failure) {
            throw logFailure(failure);
        }
        for (IntentRecord record : records) {
            if (record.instructionId().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private InstructionResult handlerFailure(RuntimeException failure) {
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", instruction.kind());
        proof.put("exceptionClass", failure.getClass().getName());
        emit(ActionCodes.UNCERTAIN, Severity.WARN, HANDLER_EXCEPTION_KEY,
                diagnosticFields(instruction, "handlerException", failure));
        return InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                ActionCodes.UNCERTAIN, HANDLER_EXCEPTION_KEY, proof, currentTick);
    }

    private InstructionResult invalidResult(String reason) {
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", instruction.kind());
        proof.put("reason", reason);
        return InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                ActionCodes.UNCERTAIN, INVALID_RESULT_KEY, proof, currentTick);
    }

    private InstructionResult mismatchUncertain(InstructionResult observed) {
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", instruction.kind());
        proof.put("reason", "instructionIdMismatch");
        return InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                ActionCodes.RESULT_MISMATCH, MISMATCH_KEY, proof, currentTick);
    }

    private InstructionResult timeoutUncertain(InstructionResult observed) {
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", instruction.kind());
        proof.put("timeoutTicks", Integer.toString(instruction.policy().timeoutTicks()));
        proof.put("startedAtTick", Long.toString(startedAtTick));
        proof.put("observedAtTick", Long.toString(currentTick));
        if (observed != null) {
            String exceptionClass = observed.evidence().get("exceptionClass");
            if (exceptionClass != null && !exceptionClass.isEmpty()) {
                proof.put("exceptionClass", exceptionClass);
            }
        }
        emit(ActionCodes.UNCERTAIN, Severity.WARN, TIMEOUT_KEY,
                diagnosticFields(instruction, "timeout", null));
        return InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                ActionCodes.UNCERTAIN, TIMEOUT_KEY, proof, currentTick);
    }

    private InstructionResult recoveryFailure(
            Instruction value, String reason, Throwable failure, long tick) {
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", value.kind());
        proof.put("reason", reason);
        if (failure != null) {
            proof.put("exceptionClass", failure.getClass().getName());
        }
        return InstructionResult.terminal(value.id(), InstructionStatus.UNCERTAIN,
                ActionCodes.RECONCILE_FAILED, RECONCILE_FAILED_KEY, proof, tick);
    }

    private InstructionResult recoveryUncertain(
            Instruction value, String code, String messageKey, Map<String, String> proof, long tick) {
        return InstructionResult.terminal(value.id(), InstructionStatus.UNCERTAIN,
                code, messageKey, proof, tick);
    }

    private boolean validTerminal(InstructionResult result, long minimumObservedTick) {
        if (!result.status().isTerminal() || result.observedAtTick() < minimumObservedTick
                || result.observedAtTick() < 0 || !validEvidence(result.evidence(), true)) {
            return false;
        }
        if (result.status() == InstructionStatus.FAILED || result.status() == InstructionStatus.UNCERTAIN) {
            return result.code().matches(CODE_PATTERN) && result.messageKey().startsWith("rts.");
        }
        return true;
    }

    private static boolean validEvidence(Map<String, String> evidence, boolean requireNonEmpty) {
        if (evidence == null || (requireNonEmpty && evidence.isEmpty())
                || evidence.size() > IntentRecord.MAX_EVIDENCE_ENTRIES) {
            return false;
        }
        for (Map.Entry<String, String> entry : evidence.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isEmpty() || key.length() > IntentRecord.MAX_KEY_LENGTH
                    || value == null || value.isEmpty() || value.length() > IntentRecord.MAX_VALUE_LENGTH) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> evidence(Instruction value, String reason) {
        Map<String, String> proof = new LinkedHashMap<>();
        proof.put("handlerKind", value.kind());
        proof.put("reason", reason);
        return proof;
    }

    private Map<String, String> mismatchFields(InstructionId observedId) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("message_key", MISMATCH_KEY);
        fields.put("handler_kind", instruction.kind());
        fields.put("expected_id", instruction.id().canonical());
        fields.put("observed_id", observedId.canonical());
        return fields;
    }

    private static Map<String, String> diagnosticFields(
            Instruction value, String reason, Throwable failure) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("handler_kind", value.kind());
        fields.put("reason", reason);
        if (failure != null) {
            String name = failure.getClass().getName();
            fields.put("exception_class", name.length() > 128 ? name.substring(0, 128) : name);
        }
        return Collections.unmodifiableMap(fields);
    }

    private void emit(String code, Severity severity, String messageKey, Map<String, String> fields) {
        Map<String, String> safe = new LinkedHashMap<>(fields);
        safe.put("message_key", messageKey);
        diagnostics.emit(new DiagnosticEvent(0L, 0L, "core.action", code, severity, null, "action",
                safe, null, null));
    }

    private static IntentLogException logFailure(RuntimeException failure) {
        if (failure instanceof IntentLogException log) {
            return log;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operation", "journal");
        fields.put("cause", failure.getClass().getSimpleName());
        IntentLogException wrapped =
                new IntentLogException(ActionCodes.INTENT_LOG, LOG_APPEND_KEY, fields);
        wrapped.initCause(failure);
        return wrapped;
    }

    private static long saturatedAdd(long tick, long delta) {
        return tick > Long.MAX_VALUE - delta ? Long.MAX_VALUE : tick + delta;
    }

    private enum State {
        IDLE,
        RUN,
        PENDING_RESULT
    }

    private final class Context implements InstructionContext {
        private final Instruction value;
        private long tick;
        private Object stateValue;
        private int lastDone;

        private Context(Instruction value, long tick) {
            this.value = value;
            this.tick = tick;
        }

        @Override
        public InstructionId instructionId() {
            return value.id();
        }

        @Override
        public com.gtnhrts.rts.api.core.TaskId taskId() {
            return value.taskId();
        }

        @Override
        public long tick() {
            return tick;
        }

        @Override
        public boolean cancelRequested() {
            return InstructionExecutor.this.cancelRequested;
        }

        @Override
        public RtsServices services() {
            return services;
        }

        @Override
        public void reportProgress(InstructionProgress progress) {
            Objects.requireNonNull(progress, "progress");
            if (progress.done() < lastDone) {
                throw new IllegalArgumentException("progress must not move backwards");
            }
            lastDone = progress.done();
        }

        @Override
        public <T> T state(Class<T> type) {
            Objects.requireNonNull(type, "type");
            if (stateValue == null) {
                return null;
            }
            if (!type.isInstance(stateValue)) {
                throw new IllegalStateException("instruction state type mismatch");
            }
            return type.cast(stateValue);
        }

        @Override
        public void state(Object newValue) {
            if (newValue == null) {
                stateValue = null;
                return;
            }
            if (stateValue != null && !stateValue.getClass().equals(newValue.getClass())) {
                throw new IllegalArgumentException("instruction state slot already holds another type");
            }
            stateValue = newValue;
        }

        private void clearState() {
            stateValue = null;
        }
    }
}
