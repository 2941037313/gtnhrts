package com.gtnhrts.rts.addons.crops.driver;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.addons.crops.driver.data.CropRunCodec;
import com.gtnhrts.rts.addons.crops.driver.data.CropRunRecord;
import com.gtnhrts.rts.addons.crops.driver.data.CropSeedBankStore;
import com.gtnhrts.rts.addons.crops.exec.CropExecKinds;
import com.gtnhrts.rts.addons.crops.plan.BreedingPlan;
import com.gtnhrts.rts.addons.crops.plan.BreedingRound;
import com.gtnhrts.rts.addons.crops.plan.CropPlanRequest;
import com.gtnhrts.rts.addons.crops.plan.CropPlanner;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * P124 crop driver: C01 TaskDriver over P122 plans and P123 instruction kinds. No world action,
 * inventory mutation, predicate prediction, task creation/START, team or server code.
 *
 * <p>P121 PlantState has no public type; hosts provide a neutral read-only state port
 * ({@link Ports#observeFields}) and act factories. P123 kinds/args/evidence remain owned by
 * P123; driver only admits actual {@link CropExecKinds} kinds and records confirmed evidence.</p>
 */
public final class CropTaskDriver implements TaskDriver {
    public static final TaskKind KIND = CropTaskKinds.TASK_KIND;
    public static final String PROGRESS_KEY = "rts.crops.driver.progress";
    public static final String WAIT_WAKE_KEY = "rts.crops.driver.wait.growth";
    public static final String WAIT_REPLAN_KEY = "rts.crops.driver.wait.replan";

    public record CropActionReceipt(ReceiptStatus status, int observed, String detail) {
        public CropActionReceipt {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(detail, "detail");
            if (observed < 0) throw new IllegalArgumentException("observed must be >= 0");
        }
        public boolean counted() {
            return status == ReceiptStatus.CONFIRMED || status == ReceiptStatus.PARTIAL;
        }
    }

    public record SeedEvidence(String itemKey, String species, String source, String evidence, long observedAtTick) {
        public SeedEvidence {
            Objects.requireNonNull(itemKey, "itemKey");
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(evidence, "evidence");
            if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        public CropSeedBankView.SeedEntry asEntry() {
            return new CropSeedBankView.SeedEntry(itemKey, species, source, evidence, observedAtTick);
        }
    }

    /**
     * Neutral host ports. planningRequest is rebuilt from fresh P121/C02/C03 observations;
     * observeFields is the §3-local read-only PlantState substitute, not a second world model.
     */
    public interface Ports {
        CropPlanRequest planningRequest(CropDriverParams params, CropRunState state, long tick);
        List<CropRoundScheduler.FieldStatus> observeFields(CropDriverParams params, CropRunState state, long tick);
        Instruction buildInstruction(TaskId taskId, InstructionId instructionId, CropDriverParams params,
                CropRunState state, int roundIndex, BreedingRound round, CropRoundScheduler.FieldStatus field,
                long tick);
        CropActionReceipt receipt(InstructionResult result, BreedingRound round);
        Optional<SeedEvidence> seedEvidence(InstructionResult result, BreedingRound round);
        boolean targetMet(CropDriverParams params, CropRunState state, long tick);
        boolean lastSourceProtected(CropDriverParams params, CropRunState state, BreedingRound round);
    }

    public record Status(CropRunState state, boolean inFlight, boolean paused, boolean waiting, boolean stopped,
            boolean completed, boolean needsAttention, boolean cancelled, boolean recoveryOnly, int diagnosticCode) {
        public Status {
            Objects.requireNonNull(state, "state");
        }
    }

    private static final class InFlight {
        final InstructionId id;
        final int roundIndex;
        final BreedingRound round;
        final CropRoundScheduler.FieldStatus field;
        InFlight(InstructionId id, int roundIndex, BreedingRound round, CropRoundScheduler.FieldStatus field) {
            this.id = id;
            this.roundIndex = roundIndex;
            this.round = round;
            this.field = field;
        }
    }

    private static final class Session {
        final CropDriverParams params;
        CropRunState state;
        StoreHandle<CropRunRecord> runHandle;
        CropSeedBankStore seedBank;
        String expectedRunChecksum;
        InFlight inFlight;
        String lastReplanSignature;
        boolean paused;
        boolean waiting;
        boolean stopped;
        boolean completed;
        boolean needsAttention;
        boolean cancelled;
        boolean recoveryOnly;
        int diagnosticCode;
        Session(CropDriverParams params) {
            this.params = params;
            this.state = CropRunState.initial(params.planId());
        }
    }

    private final Ports ports;
    private final DataStore dataStore;
    private final ScopeId scope;
    private final CropWaitPolicy waitPolicy;
    private final CropReplanPolicy replanPolicy;
    private final LinkedHashMap<TaskId, Session> sessions = new LinkedHashMap<>();

    public CropTaskDriver(Ports ports, DataStore dataStore, ScopeId scope) {
        this(ports, dataStore, scope, CropWaitPolicy.standard(), CropReplanPolicy.standard());
    }

    public CropTaskDriver(Ports ports, DataStore dataStore, ScopeId scope, CropWaitPolicy waitPolicy,
            CropReplanPolicy replanPolicy) {
        this.ports = Objects.requireNonNull(ports, "ports");
        this.dataStore = Objects.requireNonNull(dataStore, "dataStore");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.waitPolicy = Objects.requireNonNull(waitPolicy, "waitPolicy");
        this.replanPolicy = Objects.requireNonNull(replanPolicy, "replanPolicy");
    }

    @Override
    public TaskKind kind() {
        return KIND;
    }

    public synchronized Optional<Status> status(TaskId id) {
        Session s = id == null ? null : sessions.get(id);
        return s == null ? Optional.empty() : Optional.of(new Status(s.state, s.inFlight != null, s.paused, s.waiting,
                s.stopped, s.completed, s.needsAttention, s.cancelled, s.recoveryOnly, s.diagnosticCode));
    }

    public synchronized Optional<CropSeedBankView> seedBank(TaskId id) {
        Session s = id == null ? null : sessions.get(id);
        return s == null || s.seedBank == null ? Optional.empty() : Optional.of(s.seedBank.view());
    }

    @Override
    public synchronized void onStart(TaskContext c) {
        Objects.requireNonNull(c, "context");
        if (sessions.containsKey(c.taskId())) {
            c.fail(CropDriverDiagnostics.failure(CropDriverDiagnostics.DATA_CORRUPT, "duplicate-session"));
            return;
        }
        CropDriverParams params;
        try {
            TaskSpec spec = c.spec();
            if (spec == null || !CropTaskKinds.KIND_ID.equals(spec.kind().id())) throw new IllegalArgumentException();
            params = CropDriverParams.decode(spec);
        } catch (RuntimeException invalid) {
            c.fail(CropDriverDiagnostics.failure(CropDriverDiagnostics.PARAMS, "invalid-params"));
            return;
        }
        Session s = new Session(params);
        sessions.put(c.taskId(), s);
        try {
            s.runHandle = dataStore.handle(new DataKey(scope, DataKey.NO_DIMENSION, CropRunCodec.KIND,
                    c.taskId().canonical()), new CropRunCodec());
            s.seedBank = new CropSeedBankStore(dataStore, scope);
        } catch (RuntimeException unavailable) {
            fail(c, s, CropDriverDiagnostics.DATA_CORRUPT, "data-unavailable");
            return;
        }
        CropSeedBankStore.LoadResult seedLoad = s.seedBank.load();
        if (seedLoad.corrupt()) {
            fail(c, s, CropDriverDiagnostics.DATA_CORRUPT, "seedbank-corrupt");
            return;
        }
        try {
            Optional<String> before;
            try {
                before = s.runHandle.currentChecksum();
            } catch (RuntimeException probeFailure) {
                // Invoke canonical load so the owning store keeps its quarantine/block policy.
                Optional<CropRunRecord> recovered = s.runHandle.load();
                if (recovered.isPresent()) throw probeFailure;
                s.expectedRunChecksum = null;
                return;
            }
            Optional<CropRunRecord> loaded = s.runHandle.load();
            Optional<String> after = s.runHandle.currentChecksum();
            if (!before.equals(after) || before.isPresent() && loaded.isEmpty()) {
                throw new IllegalStateException("checksum-changed");
            }
            // For a valid existing real handle this is the exact observed envelope checksum. Both
            // empty means a fresh file (or a legacy checksum-less fake) and is created with null.
            s.expectedRunChecksum = after.orElse(null);
            if (loaded.isPresent()) {
                CropRunRecord record = loaded.get();
                if (record.schemaVersion() != CropRunCodec.VERSION || !record.taskId().equals(c.taskId().canonical())
                        || !record.planId().equals(params.planId())) {
                    fail(c, s, CropDriverDiagnostics.DATA_CORRUPT, "run-record-mismatch");
                    return;
                }
                s.state = new CropRunState(params.planId(), record.completedRounds(), record.replans(),
                        record.noProgressRounds(), record.waitStartedTick(), 0);
            }
        } catch (RuntimeException corruptOrTooNew) {
            fail(c, s, CropDriverDiagnostics.DATA_CORRUPT, "run-record-corrupt");
            return;
        }
    }

    @Override
    public synchronized void onTick(TaskContext c) {
        Objects.requireNonNull(c, "context");
        Session s = sessions.get(c.taskId());
        if (s == null || s.stopped || s.completed || s.paused || s.cancelled || s.needsAttention || s.recoveryOnly
                || s.inFlight != null) return;
        long tick = c.tick();
        s.waiting = false;
        CropPlanRequest request;
        try {
            request = ports.planningRequest(s.params, s.state, tick);
        } catch (RuntimeException unavailable) {
            request = null;
        }
        if (request == null || !request.goal().equals(s.params.goal())
                || request.policy().maxRounds() > s.params.maxRounds()
                || request.policy().keepLastParents() != s.params.keepLastParents()) {
            fail(c, s, CropDriverDiagnostics.PLAN_INFEASIBLE, "plan-request-mismatch");
            return;
        }
        BreedingPlan plan;
        try {
            plan = CropPlanner.plan(request);
        } catch (RuntimeException invalid) {
            fail(c, s, CropDriverDiagnostics.PLAN_INFEASIBLE, "planner-failed");
            return;
        }
        if (plan == null || !plan.ready()) {
            fail(c, s, CropDriverDiagnostics.PLAN_INFEASIBLE, "plan-blocked");
            return;
        }
        if (plan.rounds().size() > s.params.maxRounds()) {
            fail(c, s, CropDriverDiagnostics.BUDGET_OR_STALL, "round-budget");
            return;
        }
        List<CropRoundScheduler.FieldStatus> fields;
        try {
            fields = ports.observeFields(s.params, s.state, tick);
        } catch (RuntimeException unavailable) {
            fields = null;
        }
        if (fields == null) {
            fail(c, s, CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT, "field-observation-unavailable");
            return;
        }
        CropRoundScheduler.Decision decision = CropRoundScheduler.next(plan, fields, s.state.completedSet(), tick,
                waitPolicy);
        switch (decision.kind()) {
            case COMPLETE -> completeOrStall(c, s, tick);
            case BLOCKED -> fail(c, s, decision.diagnosticCode() == 0
                    ? CropDriverDiagnostics.PLAN_INFEASIBLE : decision.diagnosticCode(), "plan-blocked");
            case REPLAN -> triggerReplan(c, s, decision.diagnosticCode(), tick,
                    observationSignature(plan, fields, s.state));
            case WAIT -> awaitFields(c, s, tick, decision);
            case ACT -> issueRound(c, s, tick, plan, decision);
            default -> throw new IllegalStateException("unknown scheduler decision");
        }
    }

    private void issueRound(TaskContext c, Session s, long tick, BreedingPlan plan,
            CropRoundScheduler.Decision decision) {
        int roundIndex = decision.roundIndex().orElseThrow();
        BreedingRound round = decision.round().orElseThrow();
        CropRoundScheduler.FieldStatus field = decision.field().orElseThrow();
        boolean protectedSource;
        try {
            protectedSource = ports.lastSourceProtected(s.params, s.state, round);
        } catch (RuntimeException unavailable) {
            protectedSource = true;
        }
        if (s.params.keepLastParents() && protectedSource) {
            fail(c, s, CropDriverDiagnostics.PROTECTED_SOURCE, "last-source-protected");
            return;
        }
        InstructionId id = c.newInstructionId();
        if (id == null) {
            fail(c, s, CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT, "instruction-id-unavailable");
            return;
        }
        Instruction instruction;
        try {
            instruction = ports.buildInstruction(c.taskId(), id, s.params, s.state, roundIndex, round, field, tick);
        } catch (RuntimeException unavailable) {
            instruction = null;
        }
        if (instruction == null || !id.equals(instruction.id())
                || !c.taskId().equals(instruction.taskId()) || !CropExecKinds.isKind(instruction.kind())) {
            fail(c, s, CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT, "p123-instruction-invalid");
            return;
        }
        if (!c.requestInstruction(instruction)) {
            s.waiting = true;
            s.state = s.state.waitingSince(tick);
            saveRun(c, s, tick);
            c.await(WAIT_REPLAN_KEY, tick + waitPolicy.minCheckTicks());
            return;
        }
        s.inFlight = new InFlight(id, roundIndex, round, field);
        s.lastReplanSignature = null;
        if (s.state.waitStartedTick() != 0L) {
            s.state = s.state.resetWait();
            saveRun(c, s, tick);
        }
        report(c, s, plan);
    }

    private void awaitFields(TaskContext c, Session s, long tick, CropRoundScheduler.Decision decision) {
        long since = s.state.waitStartedTick() == 0L ? tick : s.state.waitStartedTick();
        if (tick - since >= waitPolicy.maxWaitTicks()) {
            fail(c, s, CropDriverDiagnostics.BUDGET_OR_STALL, "wait-budget");
            return;
        }
        long wake = decision.wakeAtTick();
        long hardWake = since + waitPolicy.maxWaitTicks();
        wake = Math.max(tick + waitPolicy.minCheckTicks(), Math.min(wake, hardWake));
        if (wake <= tick) wake = tick + waitPolicy.minCheckTicks();
        if (s.state.waitStartedTick() == 0L) s.state = s.state.waitingSince(tick);
        s.waiting = true;
        if (!saveRun(c, s, tick)) return;
        c.await(WAIT_WAKE_KEY, wake);
    }

    private void completeOrStall(TaskContext c, Session s, long tick) {
        boolean met;
        try {
            met = ports.targetMet(s.params, s.state, tick);
        } catch (RuntimeException unavailable) {
            met = false;
        }
        if (met) {
            s.completed = true;
            s.waiting = false;
            saveRun(c, s, tick);
            c.reportProgress(new TaskProgress(Math.min(s.state.completedRounds().size(), s.params.maxRounds()),
                    s.params.maxRounds(), PROGRESS_KEY));
            c.complete();
            return;
        }
        s.state = s.state.noProgress();
        int budget = Math.min(s.params.maxReplans(), replanPolicy.maxReplans());
        if (s.state.noProgressRounds() >= replanPolicy.noProgressRounds()) {
            fail(c, s, CropDriverDiagnostics.BUDGET_OR_STALL, "no-progress");
            return;
        }
        if (s.state.replans() >= budget) {
            fail(c, s, CropDriverDiagnostics.REPLAN_BUDGET, "replan-budget");
            return;
        }
        s.state = s.state.replanned();
        saveRun(c, s, tick);
        s.waiting = true;
        c.await(WAIT_REPLAN_KEY, tick + waitPolicy.minCheckTicks());
    }

    private void triggerReplan(TaskContext c, Session s, int diagnosticCode, long tick, String signature) {
        if (signature.equals(s.lastReplanSignature)) {
            fail(c, s, CropDriverDiagnostics.BUDGET_OR_STALL, "same-observation-replan");
            return;
        }
        int budget = Math.min(s.params.maxReplans(), replanPolicy.maxReplans());
        if (s.state.replans() >= budget) {
            fail(c, s, CropDriverDiagnostics.REPLAN_BUDGET, "replan-budget");
            return;
        }
        s.state = s.state.replanned();
        s.lastReplanSignature = signature;
        s.waiting = true;
        if (!saveRun(c, s, tick)) return;
        c.await(WAIT_REPLAN_KEY, tick + waitPolicy.minCheckTicks());
    }

    @Override
    public synchronized void onInstructionResult(TaskContext c, InstructionResult result) {
        Objects.requireNonNull(c, "context");
        Objects.requireNonNull(result, "result");
        Session s = sessions.get(c.taskId());
        if (s == null || s.recoveryOnly || s.inFlight == null || !s.inFlight.id.equals(result.instructionId())
                || !result.status().isTerminal()) return;
        InFlight active = s.inFlight;
        s.inFlight = null;
        s.waiting = false;
        CropActionReceipt receipt;
        try {
            receipt = ports.receipt(result, active.round);
        } catch (RuntimeException unavailable) {
            receipt = null;
        }
        if (result.status() == InstructionStatus.UNCERTAIN || receipt == null
                || receipt.status() == ReceiptStatus.UNCONFIRMED) {
            s.needsAttention = true;
            s.diagnosticCode = CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT;
            if (result.status() != InstructionStatus.UNCERTAIN) {
                fail(c, s, CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT, "receipt-unconfirmed");
            }
            return;
        }
        if (!receipt.counted()) {
            fail(c, s, CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT, "receipt-not-confirmed");
            return;
        }
        long tick = c.tick();
        if (receipt.status() == ReceiptStatus.CONFIRMED) {
            Optional<SeedEvidence> evidence;
            try {
                evidence = ports.seedEvidence(result, active.round);
            } catch (RuntimeException unavailable) {
                evidence = Optional.empty();
            }
            if (evidence != null && evidence.isPresent()) {
                CropSeedBankStore.AppendResult appended = s.seedBank == null ? null
                        : s.seedBank.append(evidence.get().asEntry());
                if (appended == null || !appended.saved()) {
                    fail(c, s, CropDriverDiagnostics.DATA_CORRUPT, "seedbank-save");
                    return;
                }
            }
            s.state = s.state.confirmedRound(active.roundIndex);
            s.lastReplanSignature = null;
            if (!saveRun(c, s, tick)) return;
            report(c, s, null);
            if (s.cancelled) return;
            boolean met;
            try {
                met = ports.targetMet(s.params, s.state, tick);
            } catch (RuntimeException unavailable) {
                met = false;
            }
            if (met) {
                s.completed = true;
                c.complete();
            }
            return;
        }
        if (s.cancelled) return;
        triggerReplan(c, s, CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT, tick, "partial:" + active.id.canonical());
    }

    @Override
    public synchronized void onPause(TaskContext c) {
        Session s = sessions.get(Objects.requireNonNull(c, "context").taskId());
        if (s != null) s.paused = true;
    }

    @Override
    public synchronized void onResume(TaskContext c) {
        Session s = sessions.get(Objects.requireNonNull(c, "context").taskId());
        if (s == null || s.stopped || s.completed || s.cancelled || s.recoveryOnly) return;
        s.paused = false;
        s.needsAttention = false;
        s.diagnosticCode = 0;
        s.waiting = false;
        s.lastReplanSignature = null;
        s.state = s.state.resetWait();
    }

    @Override
    public synchronized void onCancel(TaskContext c) {
        Session s = sessions.get(Objects.requireNonNull(c, "context").taskId());
        if (s == null) return;
        s.cancelled = true;
        s.paused = false;
        s.waiting = false;
    }

    @Override
    public synchronized void onRecover(TaskContext c, RecoveryReport report) {
        Objects.requireNonNull(c, "context");
        Objects.requireNonNull(report, "report");
        Session existing = sessions.get(c.taskId());
        if (existing == null) {
            CropDriverParams params;
            try {
                params = CropDriverParams.decode(c.spec());
            } catch (RuntimeException invalid) {
                return;
            }
            existing = new Session(params);
            sessions.put(c.taskId(), existing);
        }
        existing.recoveryOnly = true;
        existing.inFlight = null;
        existing.waiting = false;
        if (report.tasksNeedingAttention().contains(c.taskId())
                || !report.unconfirmedInstructions().isEmpty()) {
            existing.needsAttention = true;
            existing.diagnosticCode = CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT;
        }
    }

    private boolean saveRun(TaskContext c, Session s, long tick) {
        if (s.runHandle == null || s.completed && s.stopped) return true;
        try {
            CropRunRecord record = new CropRunRecord(CropRunCodec.VERSION, c.taskId().canonical(), s.params.planId(),
                    s.state.completedRounds(), s.state.replans(), s.state.noProgressRounds(),
                    s.state.waitStartedTick(), Math.max(0L, tick));
            String saved = s.runHandle.save(record, s.expectedRunChecksum);
            s.expectedRunChecksum = saved;
            return true;
        } catch (RuntimeException unavailable) {
            fail(c, s, CropDriverDiagnostics.DATA_CORRUPT, "run-record-save");
            return false;
        }
    }

    private void report(TaskContext c, Session s, BreedingPlan plan) {
        int total = s.params.maxRounds();
        int done = Math.min(total, s.state.completedRounds().size());
        c.reportProgress(new TaskProgress(done, total, PROGRESS_KEY));
    }

    private void fail(TaskContext c, Session s, int diagnosticCode, String detail) {
        s.stopped = true;
        s.waiting = false;
        s.diagnosticCode = diagnosticCode;
        c.fail(CropDriverDiagnostics.failure(diagnosticCode, detail));
    }

    private static String observationSignature(BreedingPlan plan, List<CropRoundScheduler.FieldStatus> fields,
            CropRunState state) {
        StringBuilder text = new StringBuilder();
        for (CropRoundScheduler.FieldStatus field : fields) {
            if (field != null) text.append(field.fieldId()).append('|').append(field.loaded()).append('|')
                    .append(field.ready()).append('|').append(field.occupied()).append('|')
                    .append(field.nextCheckTick()).append(';');
        }
        return plan.rounds().size() + ":" + state.completedRounds().size() + ":" + text;
    }
}
