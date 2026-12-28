package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.FormationVerifier;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.BuildStage;
import com.gtnhrts.rts.archcore.build.plan.BuildTaskKinds;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import com.gtnhrts.rts.architect.build.plan.BuildWorkOrderService;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Instance-only build driver engine. It reads P089 work orders/projections, submits at most one
 * instruction through TaskContext, and accepts only read-back/formation evidence. It never writes
 * the world, opens windows, touches inventory or executes a handler.
 */
public final class BuildDriverEngine {
    /** Narrow P089 service seam; production adapter delegates to BuildWorkOrderService. */
    public interface OrderPort {
        Optional<WorkOrder> find(String orderId);
        Optional<WorkOrder> findByPlan(String planId);
        WorkOrder restore(String orderId, Map<String, String> taskParams);
        WorkOrder reevaluate(String orderId);
        WorkOrder replan(String orderId);
        List<SupplyClaim> ensureProduction(String orderId);
        List<SupplyClaim> consumeClaims(String orderId, Collection<ItemKey> keys);
        List<SupplyClaim> releaseClaims(String orderId, String reasonKey);
        List<SupplyClaim> claimsOf(String orderId);
        ProjectionModel currentModel();
    }

    /** P089 WorkOrder does not carry BuildPlan/BuildSite; host supplies the current immutable pair. */
    public interface PlanSource {
        BuildPlan plan(WorkOrder order);
        BuildSite site(WorkOrder order);
    }

    public static final class ServiceOrderPort implements OrderPort {
        private final BuildWorkOrderService service;
        public ServiceOrderPort(BuildWorkOrderService service) { this.service = Objects.requireNonNull(service, "service"); }
        public Optional<WorkOrder> find(String orderId) { return service.find(orderId); }
        public Optional<WorkOrder> findByPlan(String planId) { return service.findByPlan(planId); }
        public WorkOrder restore(String orderId, Map<String, String> params) { return service.restore(orderId, params); }
        public WorkOrder reevaluate(String orderId) { return service.reevaluate(orderId); }
        public WorkOrder replan(String orderId) { return service.replan(orderId); }
        public List<SupplyClaim> ensureProduction(String orderId) { return service.ensureProduction(orderId); }
        public List<SupplyClaim> consumeClaims(String orderId, Collection<ItemKey> keys) {
            return service.consumeClaims(orderId, keys);
        }
        public List<SupplyClaim> releaseClaims(String orderId, String reasonKey) {
            return service.releaseClaims(orderId, reasonKey);
        }
        public List<SupplyClaim> claimsOf(String orderId) { return service.claimsOf(orderId); }
        public ProjectionModel currentModel() { return service.currentModel().orElse(null); }
    }

    public static final class RunState {
        public WorkOrder order;
        public ProjectionModel model;
        public final BuildStageMachine machine = new BuildStageMachine();
        public int stageIndex;
        public int stepIndex;
        public int retries;
        public int verifiedCells;
        public int totalCells;
        public long nextRetryTick;
        public long lastTick = -1L;
        public InstructionId inFlight;
        public BuildInstructionArgs inFlightArgs;
        public boolean paused;
        public boolean cancelled;
        public boolean uncertain;
        public TaskContext context;
    }

    private final OrderPort orders;
    private final PlanSource plans;
    private final BuildWorldView world;
    private final FormationVerifier formation;
    private final BuildDriverDiagnostics diagnostics;
    private final BuildStepGate stepGate = new BuildStepGate();
    private final BuildMaterialGate materialGate = new BuildMaterialGate();
    private final BuildAcceptanceGate acceptanceGate = new BuildAcceptanceGate();
    private final BuildInstructionFactory instructionFactory = new BuildInstructionFactory();
    private final Map<TaskId, RunState> states = new LinkedHashMap<>();
    private final Map<TaskId, BuildRecoveryReport> recoveryReports = new LinkedHashMap<>();

    public BuildDriverEngine(BuildWorkOrderService service, PlanSource plans, BuildWorldView world,
            FormationVerifier formation, BuildDriverDiagnostics diagnostics) {
        this(new ServiceOrderPort(service), plans, world, formation, diagnostics);
    }

    public BuildDriverEngine(OrderPort orders, PlanSource plans, BuildWorldView world,
            FormationVerifier formation, BuildDriverDiagnostics diagnostics) {
        this.orders = Objects.requireNonNull(orders, "orders");
        this.plans = Objects.requireNonNull(plans, "plans");
        this.world = Objects.requireNonNull(world, "world");
        this.formation = Objects.requireNonNull(formation, "formation");
        this.diagnostics = diagnostics == null ? BuildDriverDiagnostics.noop() : diagnostics;
    }

    public Optional<RunState> state(TaskId taskId) { return Optional.ofNullable(states.get(taskId)); }
    public Optional<BuildRecoveryReport> lastRecoveryReport(TaskId taskId) {
        return Optional.ofNullable(recoveryReports.get(taskId));
    }

    public void onStart(TaskContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        String orderId = ctx.spec().params().get(BuildTaskKinds.PARAM_ORDER_ID);
        if (orderId == null || orderId.isBlank()) { fail(ctx, "RTS-BLD-035", "missing-order"); return; }
        WorkOrder order = orders.find(orderId).orElse(null);
        if (order == null) {
            try { order = orders.restore(orderId, ctx.spec().params()); }
            catch (RuntimeException failure) { order = null; }
        }
        if (order == null || order.stale()) { fail(ctx, "RTS-BLD-035", "stale-or-missing-order"); return; }
        try {
            WorkOrder fresh = orders.reevaluate(orderId);
            if (fresh == null || fresh.stale()) { fail(ctx, "RTS-BLD-035", "stale-or-missing-order"); return; }
            order = fresh;
        } catch (RuntimeException failure) { fail(ctx, "RTS-BLD-035", "start-reevaluate-failed"); return; }
        try { orders.ensureProduction(orderId); }
        catch (RuntimeException failure) { fail(ctx, "RTS-BLD-033", "material-binding-or-production"); return; }
        RunState state = new RunState();
        state.order = order;
        state.model = orders.currentModel();
        BuildPlan startPlan = plans.plan(order);
        state.totalCells = startPlan == null ? totalCells(order) : executableCells(startPlan, order, state.model);
        state.context = ctx;
        states.put(ctx.taskId(), state);
        boolean waiting = !order.productionNeeds().isEmpty() && !order.stages().isEmpty();
        state.machine.transition(waiting ? BuildStageMachine.State.WAITING_MATERIAL
                : BuildStageMachine.State.DISPATCHING);
        report(ctx, state, waiting ? "rts.architect.build.driver.progress.waiting_material"
                : "rts.architect.build.driver.progress.dispatching");
        if (waiting) ctx.await("rts.architect.build.driver.waiting.material", ctx.tick() + 20L);
    }

    public void onTick(TaskContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        RunState state = states.get(ctx.taskId());
        if (state == null) { onStart(ctx); state = states.get(ctx.taskId()); if (state == null) return; }
        state.context = ctx;
        if (state.paused || state.cancelled || state.uncertain || state.machine.isTerminal()) return;
        long tick = ctx.tick();
        if (state.lastTick == tick) return;
        state.lastTick = tick;
        if (state.inFlight != null) return;
        if (tick < state.nextRetryTick) {
            ctx.await("rts.architect.build.driver.waiting.retry", state.nextRetryTick);
            return;
        }
        WorkOrder previous = state.order;
        WorkOrder order;
        try { order = orders.reevaluate(previous.orderId()); }
        catch (RuntimeException failure) { fail(ctx, "RTS-BLD-035", "reevaluate-failed"); return; }
        if (order == null) { fail(ctx, "RTS-BLD-035", "stale-after-reevaluate"); return; }
        boolean revisionChanged = world.revision() != previous.worldRevision()
                || order.worldRevision() != previous.worldRevision();
        boolean identityChanged = !order.planId().equals(previous.planId())
                || !order.planHash().equals(previous.planHash());
        if (revisionChanged || identityChanged) {
            try { order = orders.replan(previous.orderId()); }
            catch (RuntimeException failure) { fail(ctx, "RTS-BLD-035", "revision-replan-failed"); return; }
            if (order == null || order.stale()) { fail(ctx, "RTS-BLD-035", "stale-after-replan"); return; }
            resetStep(state);
        } else if (order.stale()) {
            fail(ctx, "RTS-BLD-035", "stale-after-reevaluate");
            return;
        }
        state.order = order;
        state.model = orders.currentModel();
        if (state.model == null) { fail(ctx, "RTS-BLD-035", "projection-missing"); return; }
        BuildPlan plan = plans.plan(order);
        BuildSite site = plans.site(order);
        if (plan == null || site == null) { fail(ctx, "RTS-BLD-035", "plan-source-missing"); return; }
        if (revisionChanged || identityChanged) {
            state.totalCells = Math.max(state.totalCells,
                    Math.min(Integer.MAX_VALUE, state.verifiedCells + executableCells(plan, order, state.model)));
            report(ctx, state, "rts.architect.build.driver.progress.partial_replanned");
        }
        if (state.stageIndex >= order.stages().size()) { finishAll(ctx, state, order, plan, site); return; }
        BuildStage stage = order.stages().get(state.stageIndex);
        if (state.stepIndex >= stage.stepIndexes().size()) {
            state.stageIndex++;
            state.stepIndex = 0;
            state.retries = 0;
            state.nextRetryTick = 0L;
            state.machine.transition(BuildStageMachine.State.STAGE_DONE);
            if (state.stageIndex >= order.stages().size()) finishAll(ctx, state, order, plan, site);
            else { state.machine.transition(BuildStageMachine.State.DISPATCHING); report(ctx, state,
                    "rts.architect.build.driver.progress.dispatching"); }
            return;
        }
        int stepIndex = stage.stepIndexes().get(state.stepIndex);
        BuildStep step = findStep(plan, stepIndex);
        if (step == null) { fail(ctx, "RTS-BLD-035", "step-missing"); return; }
        BuildStepGate.Decision gate = stepGate.evaluate(order, stage, step, state.model, world, tick);
        if (!gate.allowed()) {
            if (gate.waitRequired()) {
                state.machine.transition(BuildStageMachine.State.WAITING_MATERIAL);
                report(ctx, state, "rts.architect.build.driver.progress.waiting_world");
                ctx.await("rts.architect.build.driver.waiting." + gate.detail(), tick + 20L);
            } else fail(ctx, gate.code(), gate.detail());
            return;
        }
        BuildMaterialGate.Decision material = materialGate.evaluate(order, orders.claimsOf(order.orderId()));
        if (!material.consumeKeys().isEmpty()) {
            try { orders.consumeClaims(order.orderId(), material.consumeKeys()); }
            catch (RuntimeException failure) { fail(ctx, "RTS-BLD-033", "consume-failed"); return; }
            material = materialGate.evaluate(order, orders.claimsOf(order.orderId()));
        }
        if (material.blocked()) {
            try { orders.ensureProduction(order.orderId()); }
            catch (RuntimeException failure) { fail(ctx, "RTS-BLD-033", "production-reopen-failed"); return; }
            material = materialGate.evaluate(order, orders.claimsOf(order.orderId()));
            if (material.blocked()) { fail(ctx, "RTS-BLD-033", material.detail()); return; }
        }
        if (material.waitRequired() || !material.ready()) {
            state.machine.transition(BuildStageMachine.State.WAITING_MATERIAL);
            report(ctx, state, "rts.architect.build.driver.progress.waiting_material");
            ctx.await("rts.architect.build.driver.waiting.material", tick + 20L);
            return;
        }
        if (step.kind() == com.gtnhrts.rts.api.build.BuildStepKind.VERIFY) {
            state.machine.transition(BuildStageMachine.State.VERIFYING);
            BuildAcceptanceResult result = acceptanceGate.verifyStep(order, stage, step, state.model, world);
            if (result.accepted()) completeStep(ctx, state, order, plan, site, stage, step);
            else fail(ctx, result.code(), "verify-readback-failed");
            return;
        }
        Instruction instruction = instructionFactory.create(ctx, order, stage, step);
        if (!ctx.requestInstruction(instruction)) {
            report(ctx, state, "rts.architect.build.driver.progress.dispatching");
            return;
        }
        state.inFlight = instruction.id();
        state.inFlightArgs = BuildInstructionArgs.parse(instruction.args());
        state.machine.transition(BuildStageMachine.State.AWAITING_RESULT);
        report(ctx, state, "rts.architect.build.driver.progress.awaiting_result");
    }

    public void onInstructionResult(TaskContext ctx, InstructionResult result) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(result, "result");
        RunState state = states.get(ctx.taskId());
        if (state == null) return;
        state.context = ctx;
        if (state.inFlight == null || !state.inFlight.equals(result.instructionId())) {
            diagnostics.emit("RTS-BLD-035", com.gtnhrts.rts.api.diag.Severity.WARN,
                    Map.of("orderId", state.order.orderId(), "detail", "unexpected-instruction-result"));
            return;
        }
        if (!evidenceMatches(state.inFlightArgs, result.evidence())) {
            diagnostics.emit("RTS-BLD-035", com.gtnhrts.rts.api.diag.Severity.WARN,
                    Map.of("orderId", state.order.orderId(), "detail", "evidence-mismatch"));
            state.uncertain = true;
            ctx.await("rts.architect.build.driver.waiting.uncertain", ctx.tick() + 20L);
            return;
        }
        if (result.status() == InstructionStatus.RUN) return;
        state.inFlight = null;
        if (result.status() == InstructionStatus.COMPLETED) {
            state.machine.transition(BuildStageMachine.State.VERIFYING);
            BuildPlan plan = plans.plan(state.order);
            BuildSite site = plans.site(state.order);
            if (plan == null || site == null) { fail(ctx, "RTS-BLD-035", "plan-source-missing"); return; }
            if (state.stageIndex >= state.order.stages().size()) { finishAll(ctx, state, state.order, plan, site); return; }
            BuildStage stage = state.order.stages().get(state.stageIndex);
            if (state.stepIndex >= stage.stepIndexes().size()) { fail(ctx, "RTS-BLD-035", "step-index-missing"); return; }
            BuildStep step = findStep(plan, stage.stepIndexes().get(state.stepIndex));
            if (step == null) { fail(ctx, "RTS-BLD-035", "step-missing"); return; }
            BuildAcceptanceResult acceptance = acceptanceGate.verifyStep(state.order, stage, step, state.model, world);
            if (acceptance.accepted()) completeStep(ctx, state, state.order, plan, site, stage, step);
            else fail(ctx, acceptance.code(), "readback-failed");
            return;
        }
        if (result.status() == InstructionStatus.PARTIAL) {
            int confirmed = partialConfirmed(state, result.evidence());
            try {
                WorkOrder replanned = orders.replan(state.order.orderId());
                state.verifiedCells += confirmed;
                state.order = replanned;
                state.model = orders.currentModel();
                resetStep(state);
                BuildPlan replannedPlan = plans.plan(replanned);
                if (replannedPlan != null && state.model != null)
                state.totalCells = Math.max(state.totalCells, Math.min(Integer.MAX_VALUE,
                            state.verifiedCells + executableCells(replannedPlan, replanned, state.model)));
                report(ctx, state, "rts.architect.build.driver.progress.partial_replanned");
            } catch (RuntimeException failure) { fail(ctx, "RTS-BLD-035", "partial-replan-failed"); }
            return;
        }
        if (result.status() == InstructionStatus.FAILED) {
            state.retries++;
            if (state.retries > BuildDriverPolicy.MAX_STEP_RETRIES) {
                fail(ctx, "RTS-BLD-034", "retry-exhausted");
            } else {
                state.nextRetryTick = ctx.tick() + BuildDriverPolicy.STEP_RETRY_BACKOFF_TICKS;
                state.machine.transition(BuildStageMachine.State.DISPATCHING);
                report(ctx, state, "rts.architect.build.driver.progress.retry_backoff");
                ctx.await("rts.architect.build.driver.waiting.retry", state.nextRetryTick);
            }
            return;
        }
        if (result.status() == InstructionStatus.CANCELLED) {
            state.cancelled = true;
            state.machine.transition(BuildStageMachine.State.CANCELLED);
            return;
        }
        if (result.status() == InstructionStatus.UNCERTAIN) {
            state.uncertain = true;
            state.machine.transition(BuildStageMachine.State.AWAITING_RESULT);
            ctx.await("rts.architect.build.driver.waiting.uncertain", ctx.tick() + 20L);
        }
    }

    public void onPause(TaskContext ctx) {
        RunState state = states.get(ctx.taskId());
        if (state != null) state.paused = true;
    }

    public void onResume(TaskContext ctx) {
        RunState state = states.get(ctx.taskId());
        if (state == null) return;
        state.paused = false;
        if (state.cancelled || state.uncertain || state.machine.isTerminal()) return;
        WorkOrder previous = state.order;
        WorkOrder order;
        try { order = orders.reevaluate(previous.orderId()); }
        catch (RuntimeException failure) { fail(ctx, "RTS-BLD-035", "resume-reevaluate-failed"); return; }
        if (order == null) { fail(ctx, "RTS-BLD-035", "resume-stale"); return; }
        boolean changed = world.revision() != previous.worldRevision()
                || order.worldRevision() != previous.worldRevision()
                || !order.planId().equals(previous.planId())
                || !order.planHash().equals(previous.planHash());
        if (changed) {
            try { order = orders.replan(previous.orderId()); }
            catch (RuntimeException failure) { fail(ctx, "RTS-BLD-035", "resume-replan-failed"); return; }
            if (order == null || order.stale()) { fail(ctx, "RTS-BLD-035", "resume-replan-stale"); return; }
            resetStep(state);
        } else if (order.stale()) { fail(ctx, "RTS-BLD-035", "resume-stale"); return; }
        state.order = order;
        state.model = orders.currentModel();
        if (state.model != null) {
            BuildPlan resumedPlan = plans.plan(order);
            if (resumedPlan != null)
                state.totalCells = Math.max(state.totalCells, Math.min(Integer.MAX_VALUE,
                        state.verifiedCells + executableCells(resumedPlan, order, state.model)));
        }
        if (state.inFlight == null && state.machine.state() != BuildStageMachine.State.DISPATCHING)
            state.machine.transition(BuildStageMachine.State.DISPATCHING);
        report(ctx, state, "rts.architect.build.driver.progress.resumed");
    }

    public void onCancel(TaskContext ctx) {
        RunState state = states.get(ctx.taskId());
        if (state == null) return;
        state.cancelled = true;
        state.machine.transition(BuildStageMachine.State.CANCELLED);
        try { orders.releaseClaims(state.order.orderId(), "rts.architect.build.driver.cancel"); }
        catch (RuntimeException failure) {
            diagnostics.emit("RTS-BLD-033", com.gtnhrts.rts.api.diag.Severity.WARN,
                    Map.of("orderId", state.order.orderId(), "detail", "release-claims-failed"));
        }
    }

    public void onRecover(TaskContext ctx, RecoveryReport report) {
        Objects.requireNonNull(ctx, "ctx");
        String orderId = ctx.spec().params().get(BuildTaskKinds.PARAM_ORDER_ID);
        WorkOrder order = orderId == null ? null : orders.find(orderId).orElse(null);
        if (order == null && orderId != null) {
            try { order = orders.restore(orderId, ctx.spec().params()); } catch (RuntimeException failure) { order = null; }
        }
        if (order != null) {
            try { order = orders.reevaluate(orderId); } catch (RuntimeException failure) { /* report stale */ }
        }
        RunState state = states.get(ctx.taskId());
        ProjectionModel model = orders.currentModel();
        BuildPlan plan = order == null ? null : plans.plan(order);
        int total = order == null || plan == null ? 0 : executableCells(plan, order, model);
        int confirmed = 0;
        if (order != null && plan != null && !order.stale()) {
            for (BuildStage stage : order.stages()) {
                for (Integer stepIndex : stage.stepIndexes()) {
                    BuildStep step = findStep(plan, stepIndex);
                    if (step == null) continue;
                    BuildAcceptanceResult check = acceptanceGate.verifyStep(order, stage, step, model, world);
                    int actionable = executableInStep(step, model);
                    int matched = step.cells().size() - actionable;
                    int verified = Math.max(0, check.verifiedCells() - (model == null ? 0 : matched));
                    confirmed += Math.min(actionable, verified);
                }
            }
        }
        int remaining = Math.max(0, total - confirmed);
        List<Integer> uncertain = new ArrayList<>();
        if (state != null && state.inFlight != null && order != null && state.stageIndex < order.stages().size()) {
            BuildStage stage = order.stages().get(state.stageIndex);
            if (state.stepIndex < stage.stepIndexes().size()) uncertain.add(stage.stepIndexes().get(state.stepIndex));
        }
        BuildRecoveryReport recovery = new BuildRecoveryReport(orderId == null ? "" : orderId, confirmed, remaining,
                uncertain, order == null || order.stale(), "read-only-recovery");
        recoveryReports.put(ctx.taskId(), recovery);
        diagnostics.emit("RTS-BLD-035", com.gtnhrts.rts.api.diag.Severity.INFO,
                Map.of("orderId", recovery.orderId(), "confirmed", Integer.toString(confirmed),
                        "remaining", Integer.toString(remaining), "stale", Boolean.toString(recovery.stale())));
    }

    public void tickByPlan(String planId) {
        if (planId == null) return;
        Optional<WorkOrder> found = orders.findByPlan(planId);
        if (found.isEmpty()) return;
        RunState state = states.get(found.get().taskId());
        if (state != null && state.context != null) onTick(state.context);
    }

    private void completeStep(TaskContext ctx, RunState state, WorkOrder order, BuildPlan plan, BuildSite site,
            BuildStage stage, BuildStep step) {
        state.verifiedCells += executableInStep(step, state.model);
        state.retries = 0;
        state.nextRetryTick = 0L;
        state.stepIndex++;
        state.machine.transition(BuildStageMachine.State.STAGE_DONE);
        if (state.stepIndex >= stage.stepIndexes().size()) {
            state.stageIndex++;
            state.stepIndex = 0;
            if (state.stageIndex >= order.stages().size()) {
                finishAll(ctx, state, order, plan, site);
                return;
            }
        }
        state.machine.transition(BuildStageMachine.State.DISPATCHING);
        report(ctx, state, "rts.architect.build.driver.progress.step_done");
    }

    private void finishAll(TaskContext ctx, RunState state, WorkOrder order, BuildPlan plan, BuildSite site) {
        int copies = copies(plan);
        BuildAcceptanceResult result = acceptanceGate.verifyFormation(order, world, formation, site, copies);
        if (!result.accepted()) { fail(ctx, result.code(), "formation-not-accepted"); return; }
        if (state.machine.state() == BuildStageMachine.State.DISPATCHING)
            state.machine.transition(BuildStageMachine.State.STAGE_DONE);
        if (!state.machine.transition(BuildStageMachine.State.ACCEPTED)) {
            diagnostics.emit("RTS-BLD-035", com.gtnhrts.rts.api.diag.Severity.ERROR,
                    Map.of("detail", "acceptance-state-transition-failed"));
            return;
        }
        report(ctx, state, "rts.architect.build.driver.progress.accepted");
        ctx.complete();
    }

    private void fail(TaskContext ctx, String code, String detail) {
        String safeCode = code == null || code.isBlank() ? "RTS-BLD-035" : code;
        String key = "rts.architect.build.driver.failure." + safeCode.toLowerCase().replace('-', '_');
        diagnostics.emit(safeCode, com.gtnhrts.rts.api.diag.Severity.ERROR,
                Map.of("detail", detail == null ? "failure" : detail));
        ctx.fail(new TaskFailure(safeCode, key, Map.of("detail", detail == null ? "failure" : detail), false));
    }

    private void report(TaskContext ctx, RunState state, String detailKey) {
        ctx.reportProgress(new TaskProgress(Math.min(state.verifiedCells, state.totalCells), state.totalCells, detailKey));
    }

    private static int totalCells(WorkOrder order) {
        int total = 0;
        for (BuildStage stage : order.stages()) total = Math.min(Integer.MAX_VALUE, total + stage.cellCount());
        return total;
    }

    private static void resetStep(RunState state) {
        state.stageIndex = 0;
        state.stepIndex = 0;
        state.retries = 0;
        state.nextRetryTick = 0L;
        state.machine.reset();
        state.machine.transition(BuildStageMachine.State.DISPATCHING);
    }

    private static int executableInStep(BuildStep step, ProjectionModel model) {
        if (model == null) return step.cells().size();
        int count = 0;
        for (com.gtnhrts.rts.api.build.PlacementCell cell : step.cells()) {
            com.gtnhrts.rts.archcore.projection.ProjectionCell pc = model.cells().get(cell.target());
            if (pc == null || pc.status() != com.gtnhrts.rts.api.build.ProjectionStatus.ALREADY_MATCHED) count++;
        }
        return count;
    }

    private static int executableCells(BuildPlan plan, WorkOrder order, ProjectionModel model) {
        if (plan == null) return 0;
        int total = 0;
        for (BuildStage stage : order.stages()) {
            for (Integer stepIndex : stage.stepIndexes()) {
                BuildStep step = findStep(plan, stepIndex);
                if (step != null) total = Math.min(Integer.MAX_VALUE, total + executableInStep(step, model));
            }
        }
        return total;
    }

    private static BuildStep findStep(BuildPlan plan, int index) {
        for (BuildStep step : plan.steps()) if (step.index() == index) return step;
        return null;
    }

    private static int copies(BuildPlan plan) {
        long copies = (long) Math.max(1, plan.array().countX()) * Math.max(1, plan.array().countY())
                * Math.max(1, plan.array().countZ());
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, copies));
    }

    private static boolean evidenceMatches(BuildInstructionArgs args, Map<String, String> evidence) {
        if (args == null || evidence == null) return false;
        for (Map.Entry<String, String> entry : args.toMap().entrySet())
            if (!entry.getValue().equals(evidence.get(entry.getKey()))) return false;
        return true;
    }

    private int partialConfirmed(RunState state, Map<String, String> evidence) {
        BuildPlan plan = plans.plan(state.order);
        if (plan == null || state.stageIndex >= state.order.stages().size()) return 0;
        BuildStage stage = state.order.stages().get(state.stageIndex);
        if (state.stepIndex >= stage.stepIndexes().size()) return 0;
        BuildStep step = findStep(plan, stage.stepIndexes().get(state.stepIndex));
        if (step == null) return 0;
        BuildAcceptanceResult readback = acceptanceGate.verifyStep(state.order, stage, step, state.model, world);
        int actionable = executableInStep(step, state.model);
        int matched = step.cells().size() - actionable;
        return Math.min(actionable, Math.max(0, readback.verifiedCells() - matched));
    }
}
