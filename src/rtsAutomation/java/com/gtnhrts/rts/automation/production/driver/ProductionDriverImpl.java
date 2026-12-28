package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.production.driver.*;
import java.util.*;

/**
 * Neutral main-thread production driver over injected Plan/Machine/Persistence/Lifecycle seams.
 * It never edits a Plan or queue row, persists Plan/stage/station, or replays an unconfirmed action.
 */
public final class ProductionDriverImpl implements ProductionDriver {
    private final DriverWiring wiring;
    private final StageSequencer sequencer = new StageSequencer();
    private final MachineRunCoordinator machineDecision = new MachineRunCoordinator();
    private final CollectionCoordinator collections = new CollectionCoordinator();
    private final PauseResumePolicy pauses = new PauseResumePolicy();
    private final RecoveryPlanner recovery = new RecoveryPlanner();
    private final DriverCancelPolicy cancels = new DriverCancelPolicy();
    private final Map<String,Run> runs = new LinkedHashMap<>();
    private static final class Run {
        ProductionOrder order; Plan plan; List<StageRun> stages = List.of(); long waitingSince = -1L;
        int runSequence, replans; boolean pauseRequested;
        boolean txActive; ProductionOrder txOrder; Plan txPlan; List<StageRun> txStages = List.of(); long txWaitingSince;
        Run(ProductionOrder order) { this.order = order; }
    }
    public ProductionDriverImpl(DriverWiring wiring) { this.wiring = Objects.requireNonNull(wiring, "wiring"); }
    private long now() { long tick = wiring.ticker.getAsLong(); if (tick < 0L) throw new IllegalArgumentException("negative tick"); return tick; }
    private Run run(String orderId) {
        if (orderId == null || orderId.isBlank()) throw new IllegalArgumentException("orderId");
        Run existing = runs.get(orderId);
        if (existing != null) return existing;
        Optional<DriverPersistence.Record> stored = wiring.persistence.load(orderId);
        if (stored != null && stored.isPresent()) {
            ProductionOrder p = stored.get().order();
            Run loaded = new Run(p);
            if (p.state() == OrderState.RUNNING || p.state() == OrderState.READY || p.state() == OrderState.WAITING) {
                loaded.order = withState(p, OrderState.RECOVERING);
                wiring.evidence.emit(orderId, "", "RTS-EXEC-027", "restart_requires_latest_replan");
                persist(loaded);
            }
            runs.put(orderId, loaded); return loaded;
        }
        Optional<ProductionOrder> source = wiring.orders.resolve(orderId, now());
        if (source == null || source.isEmpty()) { wiring.evidence.emit(orderId, "", "RTS-EXEC-001", "order_not_found"); return null; }
        Run opened = new Run(source.get()); runs.put(orderId, opened); persist(opened); return opened;
    }
    private static ProductionOrder withState(ProductionOrder p, OrderState state) {
        return new ProductionOrder(p.orderId(), p.taskId(), p.entryId(), p.scope(), p.targetKey(), p.targetCount(),
                p.confirmedProduced(), state, p.planGeneration(), p.baselineRef(), p.openedTick());
    }
    private static ProductionOrder withProgress(ProductionOrder p, int produced, OrderState state, int generation) {
        return new ProductionOrder(p.orderId(), p.taskId(), p.entryId(), p.scope(), p.targetKey(), p.targetCount(),
                produced, state, generation, p.baselineRef(), p.openedTick());
    }
    private void checkpoint(Run run) {
        run.txActive = true; run.txOrder = run.order; run.txPlan = run.plan; run.txStages = run.stages; run.txWaitingSince = run.waitingSince;
    }
    private boolean persist(Run run) {
        List<DriverPersistence.ReceiptRef> refs = new ArrayList<>();
        for (StageRun stage : run.stages) for (Receipt r : stage.receipts())
            refs.add(new DriverPersistence.ReceiptRef(r.receiptId(), r.kind(), r.key(), r.expected(), r.observed(), r.status(), r.observedTick()));
        try {
            wiring.persistence.save(new DriverPersistence.Record(run.order, refs));
            run.txActive = false; return true;
        }
        catch (DriverPersistence.Failure | RuntimeException failure) {
            if (run.txActive) {
                run.order = run.txOrder; run.plan = run.txPlan; run.stages = run.txStages; run.waitingSince = run.txWaitingSince;
                run.txActive = false;
            }
            String code = failure instanceof DriverPersistence.Failure f ? f.code : "RTS-EXEC-025";
            wiring.evidence.emit(run.order.orderId(), "", code.matches("RTS-[A-Z]+-[0-9]{3}") ? code : "RTS-EXEC-025", "persistence_failed");
            return false;
        }
    }
    private static boolean terminal(OrderState s) { return s == OrderState.COMPLETED || s == OrderState.FAILED || s == OrderState.CANCELLED; }
    private void attention(Run run, String code, String reason, boolean queueFailed) {
        run.order = withState(run.order, OrderState.NEEDS_ATTENTION);
        wiring.evidence.emit(run.order.orderId(), "", code, reason); persist(run);
        if (queueFailed) wiring.lifecycle.failed(run.order.scope(), run.order.entryId(), run.order.orderId(), code);
    }
    @Override public void tick(String orderId) {
        synchronized (this) {
            Run run = run(orderId); if (run == null) return; checkpoint(run); tickInternal(run);
        }
    }
    private void tickInternal(Run run) {
        String orderId = run.order.orderId(); long tick = now();
        if (terminal(run.order.state())) return;
        if (run.order.state() == OrderState.PAUSED) { pausedTick(run, tick); return; }
        if (run.order.state() == OrderState.NEEDS_ATTENTION) return;
        if (run.order.state() == OrderState.RECOVERING) { run.plan = null; run.stages = List.of(); }
        if (run.plan == null) {
            if (!plan(run, tick)) return;
            return;
        }
        ReplanTrigger.Trigger gate = new ReplanTrigger().evaluate(run.plan.status(), run.plan.generation() == run.order.planGeneration(),
                false, run.plan.worldRevision() >= 0L);
        if (!gate.executable()) { attention(run, gate.code(), "plan_gate_" + gate.kind().name().toLowerCase(Locale.ROOT), true); return; }
        boolean changed = false;
        // Advance every already-touched run; stages are independent and may finish together.
        for (int i = 0; i < run.stages.size(); i++) {
            StageRun stage = run.stages.get(i); PlanStage spec = run.plan.stages().get(i);
            if (stage.state() == StageState.FAILED || stage.state() == StageState.CANCELLED || stage.state() == StageState.DONE) continue;
            if (stage.machineRun().isEmpty()) {
                if (stage.state() == StageState.PENDING) { replace(run, sequencer.move(stage, StageState.READY, tick)); changed = true; continue; }
                if (stage.state() == StageState.READY) continue;
                attention(run, "RTS-EXEC-030", "missing_machine_run", true); return;
            }
            MachineRun before = stage.machineRun().get();
            if (before.phase() == MachinePhase.DONE) { collect(run, i, stage, spec, before, tick); if (run.order.state() == OrderState.NEEDS_ATTENTION) return; continue; }
            MachineRun advanced = wiring.machines.advance(before, tick);
            if (advanced == null) { if (tryReplan(run, tick, "machine_advance_unconfirmed")) plan(run, tick); return; }
            if (advanced.phase() == MachinePhase.FAILED) {
                replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.FAILED, stage.assignedStation(), stage.deviation(), Optional.of(advanced), stage.receipts(), stage.retryCount()));
                if (tryReplan(run, tick, "machine_failed")) plan(run, tick); return;
            }
            StageRun updated = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), mapPhase(advanced.phase()), stage.assignedStation(), stage.deviation(), Optional.of(advanced), stage.receipts(), stage.retryCount());
            replace(run, updated); changed = true;
            if (advanced.phase() == MachinePhase.DONE) { collect(run, i, updated, spec, advanced, tick); if (run.order.state() == OrderState.NEEDS_ATTENTION) return; }
        }
        if (sequencer.firstPending(run.stages) < 0) { finishIfComplete(run, tick); return; }
        if (changed) { if (!persist(run)) return; }
        Set<String> busy = new HashSet<>();
        for (StageRun s : run.stages) if (s.machineRun().isPresent()) {
            MachinePhase p = s.machineRun().get().phase();
            if (p != MachinePhase.DONE && p != MachinePhase.FAILED) busy.add(s.machineRun().get().stationId());
        }
        boolean dispatched = false, waited = false;
        for (int i = 0; i < run.stages.size(); i++) {
            StageRun stage = run.stages.get(i); if (stage.state() != StageState.READY) continue;
            PlanStage spec = run.plan.stages().get(i);
            boolean sharedPort = spec.flags().contains(StageFlag.SHARED_PORT);
            BatchAllocator.Allocation allocation = new BatchAllocator().allocate(spec, 1, Math.max(1, spec.batches()),
                    MachineRunCoordinator.MAX_CONCURRENT, sharedPort);
            if (!allocation.code().isEmpty()) { attention(run, allocation.code(), "batch_capacity_rejected", true); return; }
            if (sharedPort && !busy.isEmpty()) {
                waited = true; wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-007", "shared_port_single_feed_serialized"); continue;
            }
            if (run.waitingSince < 0L) run.waitingSince = tick;
            DispatchDecision dispatch = wiring.machines.dispatch(stage, Collections.unmodifiableSet(busy), Map.of(), tick);
            MachineRunCoordinator.Decision decision = machineDecision.consider(stage, dispatch, busy.size(), run.waitingSince, tick);
            if (!decision.dispatch()) {
                waited = true;
                if (!decision.waitRequired() || "RTS-EXEC-024".equals(decision.code())) { attention(run, "RTS-EXEC-024".equals(decision.code()) ? "RTS-EXEC-024" : decision.code().isEmpty() ? "RTS-EXEC-004" : decision.code(), "machine_dispatch_wait", false); return; }
                wiring.evidence.emit(orderId, spec.stageId(), decision.code(), "machine_dispatch_backoff"); continue;
            }
            String station = dispatch.stationId().orElseThrow();
            if (busy.contains(station) || busy.size() >= MachineRunCoordinator.MAX_CONCURRENT) { waited = true; wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-007", "physical_port_or_machine_busy"); continue; }
            String runId = orderId + ":" + i + ":" + run.order.planGeneration() + ":" + (++run.runSequence);
            Optional<PlanDeviation> deviation = Optional.empty();
            if (spec.preferredStation().isPresent() && !spec.preferredStation().get().value().equals(station)) {
                deviation = Optional.of(new PlanDeviation(spec.preferredStation().get().value(), station, "RTS-EXEC-006", tick));
                wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-006", "station_changed_within_same_generation");
            }
            MachineRun machine = new MachineRun(runId, station, spec.recipeId().value(), spec.batches(), MachinePhase.PREPARE,
                    List.of(), new OutputOwner(orderId, i, runId), Map.of(), Map.of(), Map.of(), tick);
            replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.CLAIMED,
                    Optional.of(station), deviation, Optional.of(machine), stage.receipts(), stage.retryCount()));
            if (!wiring.lifecycle.executing(run.order.scope(), run.order.entryId(), orderId)) { attention(run, "RTS-EXEC-030", "executing_callback_rejected", true); return; }
            wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-005", "dispatched_neutral_station"); busy.add(station); dispatched = true;
        }
        if (dispatched) run.waitingSince = waited ? run.waitingSince : -1L;
        if (waited && !dispatched) { if (run.order.state() != OrderState.NEEDS_ATTENTION) run.order = withState(run.order, OrderState.WAITING); persist(run); return; }
        if (dispatched) persist(run);
    }
    private static StageState mapPhase(MachinePhase phase) {
        return switch (phase) {
            case PREPARE, LOAD -> StageState.LOADING; case CONFIGURE -> StageState.CONFIGURING; case START -> StageState.STARTING;
            case WAIT -> StageState.WAITING; case COLLECT -> StageState.COLLECTING; case DRAIN -> StageState.DRAINING; case RELEASE -> StageState.RELEASING;
            case DONE -> StageState.COLLECTING; case FAILED -> StageState.FAILED;
        };
    }
    /** Pause/emergency only finishes an already-touched run through host finishSafely; never dispatches. */
    private void pausedTick(Run run, long tick) {
        if (run.plan == null) return;
        for (StageRun stage : run.stages) {
            if (stage.machineRun().isEmpty()) continue;
            MachineRun before = stage.machineRun().get();
            if (before.phase() == MachinePhase.DONE || before.phase() == MachinePhase.FAILED) continue;
            MachineRun safe = wiring.machines.finishSafely(before, tick);
            if (safe == null) { attention(run, "RTS-EXEC-027", "safe_finish_unconfirmed", false); return; }
            if (safe.phase() == before.phase()) return;
            StageState mapped = mapPhase(safe.phase());
            StageRun updated = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), mapped,
                    stage.assignedStation(), stage.deviation(), Optional.of(safe), stage.receipts(), stage.retryCount());
            replace(run, updated);
            if (safe.phase() == MachinePhase.FAILED) { attention(run, "RTS-EXEC-027", "safe_finish_failed_evidence_retained", false); return; }
            if (safe.phase() == MachinePhase.DONE) collect(run, stage.stageIndex(), updated, run.plan.stages().get(stage.stageIndex()), safe, tick);
            else persist(run);
            return;
        }
    }
    private boolean tryReplan(Run run, long tick, String reason) {
        if (run.replans >= ReplanTrigger.ORDER_REPLANS) { attention(run, "RTS-EXEC-016", "replan_budget_exhausted", true); return false; }
        run.replans++; run.plan = null; run.stages = List.of(); run.waitingSince = -1L;
        run.order = withState(run.order, OrderState.RECOVERING);
        wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-006", "replan_" + reason);
        return true;
    }
    private void replace(Run run, StageRun updated) {
        List<StageRun> next = new ArrayList<>(run.stages); next.set(updated.stageIndex(), updated); run.stages = List.copyOf(next);
    }
    private boolean plan(Run run, long tick) {
        OrderState priorState = run.order.state();
        Optional<PlanRequest> request = wiring.requests.latest(run.order, tick);
        if (request == null || request.isEmpty()) { wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-001", "plan_request_missing"); if (run.order.state() != OrderState.PLANNING) run.order = withState(run.order, OrderState.PLANNING); persist(run); return false; }
        Plan preview;
        try { preview = wiring.plans.preview(request.get()); }
        catch (RuntimeException failure) { wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-002", "plan_preview_failed"); return false; }
        if (preview == null) { wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-002", "plan_preview_missing"); return false; }
        if (preview.status() != PlanStatus.READY) {
            run.order = withState(run.order, OrderState.WAITING);
            String code = preview.status() == PlanStatus.WAITING_FOR_SELECTION ? "RTS-EXEC-003" : preview.status() == PlanStatus.BUDGET_EXHAUSTED ? "RTS-EXEC-016" : "RTS-EXEC-002";
            wiring.evidence.emit(run.order.orderId(), "", code, "plan_" + preview.status().name().toLowerCase(Locale.ROOT));
            if (preview.status() != PlanStatus.WAITING_FOR_SELECTION) wiring.lifecycle.waitingManual(run.order.scope(), run.order.entryId(), run.order.orderId(), code);
            persist(run); return false;
        }
        Plan submitted;
        try { submitted = wiring.plans.submit(request.get(), preview.id()); }
        catch (RuntimeException failure) { wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-002", "plan_submit_failed"); return false; }
        if (submitted == null || submitted.status() != PlanStatus.READY || submitted.id().equals(preview.id())) {
            if (submitted == null || submitted.status() != PlanStatus.READY) wiring.lifecycle.waitingManual(run.order.scope(), run.order.entryId(), run.order.orderId(), "RTS-EXEC-002");
            wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-018", "submitted_plan_not_executable"); return false;
        }
        run.plan = submitted; run.stages = sequencer.planStages(submitted, run.order.state());
        int generation = Math.max(0, (int) Math.min(Integer.MAX_VALUE, submitted.generation()));
        run.order = withProgress(run.order, run.order.confirmedProduced(), OrderState.RUNNING, generation);
        if (run.replans == 0 && priorState == OrderState.PLANNING && !wiring.lifecycle.opened(run.order.scope(), run.order.entryId(), run.order.orderId()))
            { attention(run, "RTS-EXEC-030", "order_binding_rejected", true); return false; }
        persist(run); return false;
    }
    private void collect(Run run, int index, StageRun stage, PlanStage spec, MachineRun machine, long tick) {
        CollectionResult result;
        try { result = wiring.machines.collect(machine, new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_OBSERVED, TailingsDisposition.RETURN_TO_SOURCE, true, 8, 10)); }
        catch (RuntimeException failure) { attention(run, "RTS-RES-015", "collection_failed", true); return; }
        if (result == null) { attention(run, "RTS-RES-015", "collection_missing", true); return; }
        CollectionCoordinator.Decision decision = collections.evaluate(result, 0);
        if (!decision.needsAttention() && decision.releaseAllowed()) {
            List<Receipt> receipts = new ArrayList<>(stage.receipts()); receipts.addAll(result.receipts());
            int produced = (int) Math.min(run.order.targetCount(), (long) run.order.confirmedProduced() + decision.confirmedDelta());
            StageRun done = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.DONE, stage.assignedStation(), stage.deviation(), Optional.of(machine), receipts, stage.retryCount());
            replace(run, done);
            run.order = withProgress(run.order, produced, run.order.state() == OrderState.PAUSED ? OrderState.PAUSED : OrderState.RUNNING, run.order.planGeneration());
            if (decision.confirmedDelta() > 0L && !wiring.lifecycle.progress(run.order.scope(), run.order.entryId(), run.order.orderId(), produced))
                { attention(run, "RTS-EXEC-030", "progress_callback_rejected", true); return; }
            persist(run);
        } else {
            replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.COLLECTING, stage.assignedStation(), stage.deviation(), Optional.of(machine), stage.receipts(), stage.retryCount()));
            attention(run, decision.code().isEmpty() ? "RTS-RES-015" : decision.code(), "collection_or_release_blocked", true);
        }
    }
    private void finishIfComplete(Run run, long tick) {
        if (run.order.confirmedProduced() < run.order.targetCount()) { attention(run, "RTS-EXEC-011", "stages_done_but_confirmed_shortfall", true); return; }
        boolean ok = wiring.lifecycle.completed(run.order.scope(), run.order.entryId(), run.order.orderId(), run.order.confirmedProduced());
        if (!ok) { attention(run, "RTS-EXEC-030", "complete_callback_rejected", true); return; }
        run.order = withState(run.order, OrderState.COMPLETED); persist(run);
    }
    @Override public void pause(String orderId) {
        synchronized (this) {
            Run run = run(orderId); if (run == null) return; checkpoint(run); PauseResumePolicy.Decision d = pauses.pause(run.order);
            if (d.accepted()) { run.pauseRequested = true; run.order = withState(run.order, d.nextState()); persist(run); }
            else if (!d.code().isEmpty() && !d.code().equals("RTS-EXEC-028")) wiring.evidence.emit(orderId, "", d.code(), "pause_rejected");
        }
    }
    @Override public void resume(String orderId) {
        synchronized (this) {
            Run run = run(orderId); if (run == null) return; checkpoint(run); PauseResumePolicy.Decision d = pauses.resume(run.order);
            if (!d.accepted()) { if (!d.code().isEmpty()) wiring.evidence.emit(orderId, "", d.code(), "resume_rejected"); return; }
            run.pauseRequested = false; run.order = withState(run.order, run.plan == null ? OrderState.RECOVERING : OrderState.RUNNING); persist(run);
        }
    }
    @Override public void emergencyStop(String orderId) {
        synchronized (this) {
            Run run = run(orderId); if (run == null) return; checkpoint(run); PauseResumePolicy.Decision d = pauses.emergencyStop(run.order);
            if (d.accepted()) { run.pauseRequested = true; run.order = withState(run.order, OrderState.NEEDS_ATTENTION); wiring.evidence.emit(orderId, "", d.code(), "emergency_stop_new_actions_halted"); persist(run); }
        }
    }
    @Override public CancelReport cancel(String orderId) {
        synchronized (this) {
            Run run = run(orderId);
            if (run == null) return new CancelReport(List.of(), List.of(), List.of(), List.of(), false);
            checkpoint(run);
            List<String> outstanding = new ArrayList<>(wiring.machines.outstandingOrders(orderId));
            DriverCancelPolicy.Decision d = cancels.cancel(run.order, new DriverCancelPolicy.Facts(run.stages,
                    wiring.machines.releasedClaims(orderId), List.of(), outstanding, List.of()));
            if (d.accepted()) {
                run.order = withState(run.order, d.state()); run.pauseRequested = true; persist(run);
                wiring.lifecycle.cancelled(run.order.scope(), run.order.entryId(), orderId, d.report().recoveryRequired());
                wiring.evidence.emit(orderId, "", "RTS-EXEC-027", "cancel_retains_inflight_no_replay");
            }
            return d.report();
        }
    }
}
