package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.production.driver.*;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.dispatch.SiteDispatcher;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchRequest;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchResult;
import com.gtnhrts.rts.automation.production.actions.*;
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
        final Map<Integer, SliceSet> sliceSets = new LinkedHashMap<>();
        final Map<Integer, StageClaim> claims = new LinkedHashMap<>();
        final Map<Integer, Map<String, Long>> consumed = new LinkedHashMap<>();
        final Map<Integer, SharedInputMerger.Result> inputMerges = new LinkedHashMap<>();
        final Map<String, MachineActionResult> p066Collects = new LinkedHashMap<>();
        final Map<Integer, Ae2Request> ae2Requests = new LinkedHashMap<>();
        final Map<Integer, LpOrder> lpOrders = new LinkedHashMap<>();
        boolean safeFinish;
        CancelReport lastReport;
        final Set<String> releasedClaimIds = new LinkedHashSet<>();
        int localTopUps, materialReplans;
        final Set<String> consumedReplanIds = new LinkedHashSet<>();
        List<Receipt> retainedReceipts = List.of();
        final Map<Integer, List<String>> siteStations = new LinkedHashMap<>();
        boolean txActive; ProductionOrder txOrder; Plan txPlan; List<StageRun> txStages = List.of(); long txWaitingSince;
        Map<Integer, SliceSet> txSliceSets = new LinkedHashMap<>();
        Map<Integer, StageClaim> txClaims = new LinkedHashMap<>();
        Map<Integer, Map<String, Long>> txConsumed = new LinkedHashMap<>();
        Map<Integer, SharedInputMerger.Result> txInputMerges = new LinkedHashMap<>();
        Map<String, MachineActionResult> txP066Collects = new LinkedHashMap<>();
        Map<Integer, Ae2Request> txAe2Requests = new LinkedHashMap<>();
        Map<Integer, LpOrder> txLpOrders = new LinkedHashMap<>();
        boolean txSafeFinish; CancelReport txLastReport; Set<String> txReleasedClaimIds = new LinkedHashSet<>();
        int txOrderReplans, txLocalTopUps, txMaterialReplans; Set<String> txConsumedReplanIds = new LinkedHashSet<>();
        List<Receipt> txRetainedReceipts = List.of();
        Map<Integer, List<String>> txSiteStations = new LinkedHashMap<>();
        Run(ProductionOrder order) { this.order = order; }
    }
    private record StageClaim(PortClaim claim, SharedGroup group, Set<String> ports) {
        StageClaim { ports = Set.copyOf(Objects.requireNonNull(ports, "ports")); Objects.requireNonNull(claim, "claim"); }
        boolean outputGroup() { return group != null && (group.kind() == SharedKind.OUTPUT_ITEM || group.kind() == SharedKind.OUTPUT_FLUID); }
    }
    /** One stage's immutable slice plan plus its currently in-flight machine runs (P074 never sees this). */
    private static final class SliceSet {
        final List<BatchAllocator.MachineSlice> slices;
        final int concurrency;
        int next;
        final TreeMap<Integer, MachineRun> active = new TreeMap<>();
        SliceSet(List<BatchAllocator.MachineSlice> slices, int concurrency) {
            this.slices = List.copyOf(slices);
            this.concurrency = Math.max(1, concurrency);
        }
        SliceSet copy() {
            SliceSet copy = new SliceSet(slices, concurrency);
            copy.next = next;
            copy.active.putAll(active);
            return copy;
        }
        boolean allCompleted() { return next >= slices.size() && active.isEmpty(); }
        int completed() { return next - active.size(); }
    }
    private static Map<Integer, SliceSet> copySlices(Map<Integer, SliceSet> source) {
        Map<Integer, SliceSet> copy = new LinkedHashMap<>();
        for (Map.Entry<Integer, SliceSet> entry : source.entrySet()) copy.put(entry.getKey(), entry.getValue().copy());
        return copy;
    }
    private void clearPlanWork(Run run) {
        run.plan = null;
        run.stages = List.of();
        run.sliceSets.clear();
        run.claims.clear();
        run.consumed.clear();
        run.inputMerges.clear();
        run.p066Collects.clear();
        run.siteStations.clear();
        run.ae2Requests.clear();
        run.lpOrders.clear();
        run.releasedClaimIds.clear();
        run.waitingSince = -1L;
    }
    private static Map<Integer, Map<String, Long>> copyConsumed(Map<Integer, Map<String, Long>> source) {
        Map<Integer, Map<String, Long>> copy = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<String, Long>> entry : source.entrySet()) copy.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        return copy;
    }
    public ProductionDriverImpl(DriverWiring wiring) { this.wiring = Objects.requireNonNull(wiring, "wiring"); }
    private long now() { long tick = wiring.ticker.getAsLong(); if (tick < 0L) throw new IllegalArgumentException("negative tick"); return tick; }
    private Run run(String orderId) {
        if (orderId == null || orderId.isBlank()) throw new IllegalArgumentException("orderId");
        Run existing = runs.get(orderId);
        if (existing != null) return existing;
        Optional<DriverPersistence.Record> stored;
        try {
            stored = wiring.persistence.load(orderId);
        } catch (RuntimeException failure) {
            wiring.evidence.emit(orderId, "", "RTS-EXEC-025", "persistence_load_rejected");
            return null;
        }
        if (stored != null && stored.isPresent()) {
            ProductionOrder p = stored.get().order();
            Run loaded = new Run(p);
            List<Receipt> restored = new ArrayList<>();
            for (DriverPersistence.ReceiptRef ref : stored.get().receipts())
                restored.add(new Receipt(ref.receiptId(), ref.kind(), ref.key(), ref.expected(), ref.observed(),
                        ref.status(), "p009-reloaded", ref.observedTick(), "p009-reloaded"));
            loaded.retainedReceipts = List.copyOf(restored);
            if (p.state() == OrderState.RUNNING || p.state() == OrderState.READY || p.state() == OrderState.WAITING) {
                loaded.order = withState(p, OrderState.RECOVERING);
                loaded.replans = 1;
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
        run.txActive = true; run.txOrder = run.order; run.txPlan = run.plan; run.txStages = run.stages;
        run.txWaitingSince = run.waitingSince; run.txSliceSets = copySlices(run.sliceSets);
        run.txClaims = new LinkedHashMap<>(run.claims); run.txConsumed = copyConsumed(run.consumed);
        run.txInputMerges = new LinkedHashMap<>(run.inputMerges);
        run.txP066Collects = new LinkedHashMap<>(run.p066Collects);
        run.txAe2Requests = new LinkedHashMap<>(run.ae2Requests);
        run.txLpOrders = new LinkedHashMap<>(run.lpOrders);
        run.txSafeFinish = run.safeFinish; run.txLastReport = run.lastReport;
        run.txReleasedClaimIds = new LinkedHashSet<>(run.releasedClaimIds);
        run.txOrderReplans = run.replans; run.txLocalTopUps = run.localTopUps; run.txMaterialReplans = run.materialReplans;
        run.txConsumedReplanIds = new LinkedHashSet<>(run.consumedReplanIds);
        run.txRetainedReceipts = run.retainedReceipts;
        run.txSiteStations = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<String>> entry : run.siteStations.entrySet())
            run.txSiteStations.put(entry.getKey(), List.copyOf(entry.getValue()));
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
                run.order = run.txOrder; run.plan = run.txPlan; run.stages = run.txStages;
                run.waitingSince = run.txWaitingSince; run.sliceSets.clear(); run.sliceSets.putAll(copySlices(run.txSliceSets));
                run.claims.clear(); run.claims.putAll(run.txClaims);
                run.consumed.clear(); run.consumed.putAll(copyConsumed(run.txConsumed));
                run.inputMerges.clear(); run.inputMerges.putAll(run.txInputMerges);
                run.p066Collects.clear(); run.p066Collects.putAll(run.txP066Collects);
                run.ae2Requests.clear(); run.ae2Requests.putAll(run.txAe2Requests);
                run.lpOrders.clear(); run.lpOrders.putAll(run.txLpOrders);
                run.safeFinish = run.txSafeFinish; run.lastReport = run.txLastReport;
                run.releasedClaimIds.clear(); run.releasedClaimIds.addAll(run.txReleasedClaimIds);
                run.replans = run.txOrderReplans; run.localTopUps = run.txLocalTopUps; run.materialReplans = run.txMaterialReplans;
                run.consumedReplanIds.clear(); run.consumedReplanIds.addAll(run.txConsumedReplanIds);
                run.retainedReceipts = run.txRetainedReceipts;
                run.siteStations.clear();
                for (Map.Entry<Integer, List<String>> entry : run.txSiteStations.entrySet())
                    run.siteStations.put(entry.getKey(), List.copyOf(entry.getValue()));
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
        if (run.safeFinish) { pausedTick(run, tick); return; }
        if (terminal(run.order.state())) return;
        if (run.order.state() == OrderState.PAUSED) { pausedTick(run, tick); return; }
        if (run.order.state() == OrderState.NEEDS_ATTENTION) return;
        if (run.order.state() == OrderState.RECOVERING) clearPlanWork(run);
        if (run.plan == null) {
            if (!plan(run, tick)) return;
            return;
        }
        ReplanTrigger.Trigger gate = new ReplanTrigger().evaluate(run.plan.status(), run.plan.generation() == run.order.planGeneration(),
                false, run.plan.worldRevision() >= 0L);
        if (!gate.executable()) { attention(run, gate.code(), "plan_gate_" + gate.kind().name().toLowerCase(Locale.ROOT), true); return; }
        boolean changed = false;
        if (!processExternalRequests(run, tick, true)) return;
        if (processReplanSignals(run, tick)) return;
        // Advance every active machine slice; slices of one stage run independently and aggregate once.
        for (int i = 0; i < run.stages.size(); i++) {
            StageRun stage = run.stages.get(i); PlanStage spec = run.plan.stages().get(i);
            if (stage.state() == StageState.FAILED || stage.state() == StageState.CANCELLED || stage.state() == StageState.DONE) continue;
            if (stage.state() == StageState.RELEASING && run.claims.containsKey(i)) {
                SliceSet releasingSet = run.sliceSets.get(i);
                if (releasingSet != null && releasingSet.allCompleted()) {
                    if (releaseClaimIfReady(run, i, stage, spec, tick)) { changed = true; continue; }
                    if (run.order.state() == OrderState.NEEDS_ATTENTION) return;
                    continue;
                }
            }
            if (stage.state() == StageState.RELEASING && !run.claims.containsKey(i)) {
                SliceSet releasingSet = run.sliceSets.get(i);
                if (releasingSet != null && releasingSet.allCompleted() && externalRequestsSatisfied(run, i)) {
                    replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.DONE,
                            stage.assignedStation(), stage.deviation(), stage.machineRun(), stage.receipts(), stage.retryCount()));
                    changed = true; continue;
                }
            }
            if (stage.state() == StageState.PENDING) {
                replace(run, sequencer.move(stage, StageState.READY, tick)); changed = true; continue;
            }
            if (stage.machineRun().isEmpty()) {
                if (stage.state() == StageState.READY) continue;
                attention(run, "RTS-EXEC-030", "missing_machine_run", true); return;
            }
            SliceSet set = run.sliceSets.get(i);
            if (set == null) {
                MachineRun carried = stage.machineRun().get();
                set = new SliceSet(List.of(new BatchAllocator.MachineSlice(0, Math.max(1, carried.batches()), 1)), 1);
                set.next = 1; set.active.put(0, carried); run.sliceSets.put(i, set);
            }
            for (Map.Entry<Integer, MachineRun> active : new ArrayList<>(set.active.entrySet())) {
                int sliceIndex = active.getKey(); MachineRun before = active.getValue();
                MachineRun advanced;
                if (wiring.machines.actionExecutor() != null) {
                    advanced = advanceWithP066(run, i, stage, spec, before, tick);
                    if (advanced == null) return;
                } else {
                    advanced = wiring.machines.advance(before, tick);
                }
                if (advanced == null) {
                    if (tryReplan(run, tick, "machine_advance_unconfirmed")) plan(run, tick);
                    return;
                }
                if (advanced.phase() == MachinePhase.FAILED) {
                    set.active.put(sliceIndex, advanced);
                    replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(),
                            StageState.FAILED, stage.assignedStation(), stage.deviation(), Optional.of(advanced),
                            stage.receipts(), stage.retryCount()));
                    if (tryReplan(run, tick, "machine_failed")) plan(run, tick);
                    return;
                }
                set.active.put(sliceIndex, advanced); changed = true;
                if (advanced.phase() == MachinePhase.DONE) {
                    if (!collectSlice(run, i, sliceIndex, spec, stage, advanced, tick, set)) return;
                    stage = run.stages.get(i);
                    if (run.order.state() == OrderState.NEEDS_ATTENTION) return;
                }
            }
            stage = run.stages.get(i);
            if (!set.allCompleted()) syncStage(run, i, stage, set);
        }
        if (sequencer.firstPending(run.stages) < 0) { finishIfComplete(run, tick); return; }
        if (changed) { if (!persist(run)) return; }
        Set<String> busy = new HashSet<>();
        for (SliceSet set : run.sliceSets.values())
            for (MachineRun active : set.active.values())
                if (active.phase() != MachinePhase.DONE && active.phase() != MachinePhase.FAILED) busy.add(active.stationId());
        boolean dispatched = false, waited = false;
        for (int i = 0; i < run.stages.size(); i++) {
            StageRun stage = run.stages.get(i);
            if (stage.state() == StageState.DONE || stage.state() == StageState.FAILED
                    || stage.state() == StageState.CANCELLED || stage.state() == StageState.RELEASING) continue;
            PlanStage spec = run.plan.stages().get(i);
            SliceSet set = run.sliceSets.get(i);
            if (set == null) {
                if (stage.state() != StageState.READY) continue;
                set = createSliceSet(run, i, spec); if (set == null) return;
                stage = run.stages.get(i);
            }
            if (set.next >= set.slices.size() || set.active.size() >= set.concurrency) continue;
            DriverMachinePort.StageConstraints constraints = wiring.machines.stageConstraints(spec);
            PortClaimScheduler actualScheduler = wiring.portClaims;
            SharedGroup claimGroup = wiring.machines.sharedGroup(spec).orElse(null);
            boolean needsShared = claimGroup != null || !constraints.requiredPorts().isEmpty()
                    || constraints.flags().contains(StageFlag.SHARED_PORT);
            StageClaim stageClaim = run.claims.get(i);
            if (needsShared && stageClaim == null) {
                if (claimGroup == null) { attention(run, "RTS-EXEC-007", "shared_group_missing", true); return; }
                if (wiring.portScheduler == null) { attention(run, "RTS-EXEC-007", "shared_scheduler_missing", true); return; }
                Set<String> requested = constraints.requiredPorts().isEmpty() ? claimGroup.ports() : constraints.requiredPorts();
                if (!claimGroup.ports().containsAll(requested) || requested.isEmpty()) {
                    attention(run, "RTS-EXEC-007", "shared_required_ports_invalid", true); return;
                }
                Optional<PortClaim> acquired;
                try { acquired = wiring.portScheduler.tryAcquire(orderId, i, claimGroup.groupId(), requested, wiring.machines.claimKind(spec)); }
                catch (SharedGroupRegistry.Rejection rejection) { attention(run, rejection.code(), "shared_claim_rejected", true); return; }
                catch (RuntimeException failure) { attention(run, "RTS-EXEC-007", "shared_claim_failed", true); return; }
                if (acquired == null || acquired.isEmpty()) {
                    waited = true;
                    String reason = actualScheduler == null ? "" : actualScheduler.waitReason(orderId, i, claimGroup.groupId(), requested, wiring.machines.claimKind(spec));
                    String code = "RTS-EXEC-007";
                    if (reason.startsWith("RTS-EXEC-")) { int colon = reason.indexOf(':'); code = colon > 0 ? reason.substring(0, colon) : reason; }
                    wiring.evidence.emit(orderId, spec.stageId(), code, "shared_claim_wait:" + reason); continue;
                }
                stageClaim = new StageClaim(acquired.get(), claimGroup, requested);
                run.claims.put(i, stageClaim);
            }
            if (stageClaim != null && stageClaim.outputGroup() && actualScheduler == null) {
                attention(run, "RTS-EXEC-007", "shared_output_scheduler_required", true); return;
            }
            if (stageClaim != null && stageClaim.group() != null
                    && (stageClaim.group().kind() == SharedKind.INPUT_ITEM || stageClaim.group().kind() == SharedKind.INPUT_FLUID)) {
                if (!ensureInputMerged(run, i, spec, stageClaim.group(), tick)) return;
            }
            boolean sharedPort = constraints.flags().contains(StageFlag.SHARED_PORT);
            if (sharedPort && !busy.isEmpty()) {
                waited = true; wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-007", "shared_port_single_feed_serialized"); continue;
            }
            while (set.next < set.slices.size() && set.active.size() < set.concurrency) {
                if (run.waitingSince < 0L) run.waitingSince = tick;
                StageRun sliceView = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(),
                        StageState.READY, Optional.empty(), Optional.empty(), Optional.empty(), stage.receipts(), stage.retryCount());
                DispatchDecision dispatch;
                List<String> siteStations = run.siteStations.get(i);
                if (siteStations == null) {
                    List<PortClaim> activeClaims = new ArrayList<>();
                    for (StageClaim held : run.claims.values()) activeClaims.add(held.claim());
                    Optional<DispatchRequest> siteRequest = wiring.machines.siteDispatchRequest(spec, sliceView,
                            Collections.unmodifiableSet(busy), Map.of(), activeClaims, tick);
                    if (siteRequest != null && siteRequest.isPresent()) {
                        DispatchResult siteResult;
                        try { siteResult = new SiteDispatcher().dispatch(siteRequest.get()); }
                        catch (RuntimeException failure) { attention(run, "RTS-EXEC-030", "site_dispatcher_failed", true); return; }
                        if (siteResult == null) { attention(run, "RTS-EXEC-004", "site_dispatcher_no_result", true); return; }
                        if (!siteResult.assigned()) {
                            waited = true;
                            String waitingReason = siteResult.waitingReason();
                            String waitCode = "WAIT_PORT".equals(waitingReason) || "WAIT_OCCUPIED".equals(waitingReason)
                                    ? "RTS-EXEC-007" : "RTS-EXEC-004";
                            wiring.evidence.emit(orderId, spec.stageId(), waitCode, "site_dispatch_wait:" + waitingReason);
                            break;
                        }
                        List<String> stations = new ArrayList<>();
                        List<BatchAllocator.MachineSlice> assignmentSlices = new ArrayList<>();
                        int totalBatches = 0;
                        for (int a = 0; a < siteResult.assignments().size(); a++) {
                            var assignment = siteResult.assignments().get(a);
                            String station = assignment.station().id().value();
                            int batches = assignment.batchCount();
                            if (station.isBlank() || batches <= 0 || stations.contains(station)
                                    || a >= MachineRunCoordinator.MAX_CONCURRENT) {
                                attention(run, "RTS-EXEC-030", "site_assignment_invalid", true); return;
                            }
                            stations.add(station); assignmentSlices.add(new BatchAllocator.MachineSlice(a, batches, 1));
                            totalBatches += batches;
                        }
                        if (stations.isEmpty() || totalBatches != spec.batches()) {
                            attention(run, "RTS-EXEC-030", "site_assignment_batch_mismatch", true); return;
                        }
                        set = new SliceSet(assignmentSlices, Math.min(stations.size(), MachineRunCoordinator.MAX_CONCURRENT));
                        run.sliceSets.put(i, set); run.siteStations.put(i, List.copyOf(stations));
                        siteStations = run.siteStations.get(i);
                        for (var assignment : siteResult.assignments())
                            wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-005",
                                    "site_dispatcher_assignment:" + assignment.station().id().value()
                                            + ":batches=" + assignment.batchCount());
                    }
                }
                if (siteStations != null) {
                    dispatch = new DispatchDecision(Optional.of(siteStations.get(set.next)), false, "");
                } else {
                    dispatch = wiring.machines.dispatch(sliceView, Collections.unmodifiableSet(busy), Map.of(), tick);
                }
                MachineRunCoordinator.Decision decision = machineDecision.consider(sliceView, dispatch, busy.size(), run.waitingSince, tick);
                if (!decision.dispatch()) {
                    waited = true;
                    if (!decision.waitRequired() || "RTS-EXEC-024".equals(decision.code())) { attention(run, "RTS-EXEC-024".equals(decision.code()) ? "RTS-EXEC-024" : decision.code().isEmpty() ? "RTS-EXEC-004" : decision.code(), "machine_dispatch_wait", false); return; }
                    wiring.evidence.emit(orderId, spec.stageId(), decision.code(), "machine_dispatch_backoff"); break;
                }
                String station = dispatch.stationId().orElseThrow();
                if (busy.contains(station) || busy.size() >= MachineRunCoordinator.MAX_CONCURRENT) { waited = true; wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-007", "physical_port_or_machine_busy"); break; }
                BatchAllocator.MachineSlice slice = set.slices.get(set.next);
                String runId = orderId + ":" + i + ":" + run.order.planGeneration() + ":" + (++run.runSequence);
                Optional<PlanDeviation> deviation = Optional.empty();
                if (spec.preferredStation().isPresent() && !spec.preferredStation().get().value().equals(station)) {
                    deviation = Optional.of(new PlanDeviation(spec.preferredStation().get().value(), station, "RTS-EXEC-006", tick));
                    wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-006", "station_changed_within_same_generation");
                }
                OutputOwner owner = new OutputOwner(orderId, i, runId);
                if (stageClaim != null && stageClaim.outputGroup() && actualScheduler != null) {
                    Optional<OutputOwner> sharedOwner = actualScheduler.outputs().ownerOfClaim(stageClaim.claim().claimId());
                    if (sharedOwner.isEmpty()) { attention(run, "RTS-EXEC-012", "shared_output_owner_missing", true); return; }
                    owner = sharedOwner.get();
                }
                int sliceIndex = set.next++;
                MachineRun machine = new MachineRun(runId, station, spec.recipeId().value(), slice.batches(), MachinePhase.PREPARE,
                        wiring.machines.actionClaims(spec, orderId, i, runId, tick), owner,
                        sliceExpectedOutputs(spec, set, sliceIndex, constraints), Map.of(), Map.of(), tick);
                set.active.put(sliceIndex, machine);
                Optional<String> assigned = stage.assignedStation().isPresent() ? stage.assignedStation() : Optional.of(station);
                Optional<PlanDeviation> firstDeviation = stage.deviation().isPresent() ? stage.deviation() : deviation;
                replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.CLAIMED,
                        assigned, firstDeviation, Optional.of(machine), stage.receipts(), stage.retryCount()));
                if (!wiring.lifecycle.executing(run.order.scope(), run.order.entryId(), orderId)) { attention(run, "RTS-EXEC-030", "executing_callback_rejected", true); return; }
                wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-005", "dispatched_neutral_station"); busy.add(station); dispatched = true;
                stage = run.stages.get(i);
            }
            if (set.next < set.slices.size()) waited = true;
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
    private SliceSet createSliceSet(Run run, int index, PlanStage spec) {
        DriverMachinePort.StageConstraints constraints = wiring.machines.stageConstraints(spec);
        SharedGroup group = wiring.machines.sharedGroup(spec).orElse(null);
        boolean shared = constraints.flags().contains(StageFlag.SHARED_PORT)
                || (group != null && (group.kind() == SharedKind.INPUT_ITEM || group.kind() == SharedKind.INPUT_FLUID));
        int quantum = Math.max(1, wiring.machines.batchQuantum(spec));
        int capacity = Math.max(1, wiring.machines.machineSlotCapacity(spec));
        BatchAllocator allocator = new BatchAllocator();
        BatchAllocator.Allocation allocation = allocator.allocate(spec, quantum, capacity,
                MachineRunCoordinator.MAX_CONCURRENT, shared);
        if (!allocation.code().isEmpty()) { attention(run, allocation.code(), "batch_capacity_rejected", true); return null; }
        List<BatchAllocator.MachineSlice> slices = allocator.slices(spec, quantum, capacity,
                MachineRunCoordinator.MAX_CONCURRENT, shared);
        if (slices.isEmpty()) { attention(run, "RTS-RES-016", "batch_slice_unavailable", true); return null; }
        SliceSet set = new SliceSet(slices, allocation.concurrency());
        run.sliceSets.put(index, set);
        return set;
    }
    private Map<String, Integer> sliceExpectedOutputs(PlanStage spec, SliceSet set, int sliceIndex,
            DriverMachinePort.StageConstraints constraints) {
        int start = 0;
        for (int j = 0; j < sliceIndex; j++) start += set.slices.get(j).batches();
        int end = start + set.slices.get(sliceIndex).batches();
        int total = 0;
        for (BatchAllocator.MachineSlice slice : set.slices) total += slice.batches();
        if (total <= 0) return Map.of();
        Map<String, Integer> expected = new LinkedHashMap<>();
        for (Map.Entry<com.gtnhrts.rts.api.resource.ResourceKey, Integer> entry : constraints.guaranteedOutputs().entrySet()) {
            long amount = entry.getValue();
            if (amount <= 0) continue;
            long share = amount * end / total - amount * start / total;
            if (share > 0) expected.put(entry.getKey().canonical(), (int) Math.min(Integer.MAX_VALUE, share));
        }
        return Collections.unmodifiableMap(expected);
    }
    private boolean recordOutputClaimEvidence(Run run, int index, StageClaim stageClaim, MachineRun machine,
            CollectionResult result) {
        PortClaimScheduler scheduler = wiring.portClaims;
        if (stageClaim == null || !stageClaim.outputGroup() || scheduler == null) return true;
        try {
            scheduler.outputs().recordMemberCollected(stageClaim.claim().claimId(), machine.stationId());
            Set<String> empty = wiring.machines.confirmedEmptyPorts(machine, result);
            if (empty != null) for (String port : empty) {
                if (!stageClaim.ports().contains(port)) {
                    attention(run, "RTS-EXEC-013", "shared_output_port_not_claimed", true); return false;
                }
                scheduler.outputs().confirmPortEmpty(stageClaim.claim().claimId(), port,
                        scheduler.registry().topologyRevision());
            }
            return true;
        } catch (SharedGroupRegistry.Rejection rejection) {
            attention(run, rejection.code(), "shared_output_evidence_rejected", true); return false;
        } catch (RuntimeException failure) {
            attention(run, "RTS-EXEC-013", "shared_output_evidence_failed", true); return false;
        }
    }
    private boolean ensureInputMerged(Run run, int index, PlanStage spec, SharedGroup group, long tick) {
        if (run.inputMerges.containsKey(index)) return true;
        if (wiring.portClaims == null) { attention(run, "RTS-EXEC-006", "shared_input_merger_missing", true); return false; }
        Optional<DriverMachinePort.SharedInputEvidence> evidence = wiring.machines.sharedInputEvidence(spec, run.order.orderId(), index);
        if (evidence == null || evidence.isEmpty()) { attention(run, "RTS-EXEC-006", "shared_input_evidence_missing", true); return false; }
        DriverMachinePort.SharedInputEvidence input = evidence.get();
        if (input == null || input.key() == null || input.key().isBlank() || input.contributions().isEmpty()) {
            attention(run, "RTS-EXEC-006", "shared_input_evidence_invalid", true); return false;
        }
        SharedInputMerger.Result merged;
        try {
            merged = wiring.portClaims.inputMerger().merge(group, input.key(), input.contributions(), input.availableBefore(), tick);
        } catch (SharedGroupRegistry.Rejection rejection) {
            attention(run, rejection.code(), "shared_input_merge_rejected", true); return false;
        } catch (RuntimeException failure) {
            attention(run, "RTS-EXEC-006", "shared_input_merge_failed", true); return false;
        }
        if (merged == null) { attention(run, "RTS-EXEC-006", "shared_input_merge_missing", true); return false; }
        run.inputMerges.put(index, merged);
        wiring.evidence.emit(run.order.orderId(), spec.stageId(), "RTS-EXEC-006",
                "shared_input_merged:group=" + group.groupId() + ":members=" + group.memberStations()
                        + ":total=" + merged.feed().total() + ":availableBefore=" + input.availableBefore()
                        + ":newlyDeducted=" + merged.newlyDeducted() + ":physicalDeposits=" + merged.feed().physicalDeposits()
                        + ":contributions=" + merged.feed().contributions().size());
        return true;
    }
    private boolean releaseClaimIfReady(Run run, int index, StageRun stage, PlanStage spec, long tick) {
        StageClaim stageClaim = run.claims.get(index);
        if (!externalRequestsSatisfied(run, index)) return false;
        if (stageClaim == null) return true;
        if (wiring.portScheduler == null) { attention(run, "RTS-EXEC-007", "shared_scheduler_missing", true); return false; }
        try {
            if (stageClaim.outputGroup()) {
                PortClaimScheduler scheduler = wiring.portClaims;
                if (scheduler == null) { attention(run, "RTS-EXEC-007", "shared_output_scheduler_required", true); return false; }
                if (!scheduler.outputs().canRelease(stageClaim.claim().claimId())) return false;
            }
            wiring.portScheduler.beginRelease(stageClaim.claim().claimId());
            wiring.portScheduler.confirmReleased(stageClaim.claim().claimId());
            run.releasedClaimIds.add(stageClaim.claim().claimId());
            run.claims.remove(index);
            replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.DONE,
                    stage.assignedStation(), stage.deviation(), stage.machineRun(), stage.receipts(), stage.retryCount()));
            return true;
        } catch (SharedGroupRegistry.Rejection rejection) {
            attention(run, rejection.code(), "shared_claim_release_rejected", true); return false;
        } catch (RuntimeException failure) {
            attention(run, "RTS-EXEC-030", "shared_claim_release_failed", true); return false;
        }
    }
    private static Optional<MachineRun> firstActive(SliceSet set) {
        return set.active.isEmpty() ? Optional.empty() : Optional.of(set.active.values().iterator().next());
    }
    private void syncStage(Run run, int index, StageRun stage, SliceSet set) {
        if (set.allCompleted()) return;
        Optional<MachineRun> representative = firstActive(set);
        StageState state = representative.isPresent() ? mapPhase(representative.get().phase()) : StageState.READY;
        replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), state,
                stage.assignedStation(), stage.deviation(), representative, stage.receipts(), stage.retryCount()));
    }
    /** Pause/emergency only finishes an already-touched run through host finishSafely; never dispatches. */
    private void pausedTick(Run run, long tick) {
        if (run.plan == null) return;
        boolean changed = false;
        if (!processExternalRequests(run, tick, false)) {
            if (run.safeFinish) run.lastReport = buildCancelReport(run);
            persist(run); return;
        }
        for (int i = 0; i < run.stages.size(); i++) {
            StageRun stage = run.stages.get(i);
            SliceSet set = run.sliceSets.get(i);
            if (set != null && !set.active.isEmpty()) {
                for (Map.Entry<Integer, MachineRun> entry : new ArrayList<>(set.active.entrySet())) {
                    int sliceIndex = entry.getKey(); MachineRun before = entry.getValue();
                    if (before.phase() == MachinePhase.FAILED) continue;
                    if (before.phase() != MachinePhase.DONE) {
                        MachineRun safe = wiring.machines.finishSafely(before, tick);
                        if (safe == null) {
                            attention(run, "RTS-EXEC-027", "safe_finish_unconfirmed", false);
                            if (run.safeFinish) run.lastReport = buildCancelReport(run);
                            return;
                        }
                        if (safe.phase() == before.phase()) continue;
                        set.active.put(sliceIndex, safe); changed = true;
                        if (safe.phase() == MachinePhase.FAILED) {
                            replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.FAILED,
                                    stage.assignedStation(), stage.deviation(), Optional.of(safe), stage.receipts(), stage.retryCount()));
                            attention(run, "RTS-EXEC-027", "safe_finish_failed_evidence_retained", false);
                            if (run.safeFinish) run.lastReport = buildCancelReport(run);
                            return;
                        }
                        if (safe.phase() != MachinePhase.DONE) {
                            syncStage(run, i, stage, set);
                            stage = run.stages.get(i);
                        }
                    }
                    if (entry.getValue().phase() == MachinePhase.DONE || set.active.get(sliceIndex) != null
                            && set.active.get(sliceIndex).phase() == MachinePhase.DONE) {
                        if (!collectSlice(run, i, sliceIndex, run.plan.stages().get(i), stage,
                                set.active.get(sliceIndex), tick, set)) {
                            if (run.safeFinish) run.lastReport = buildCancelReport(run);
                            persist(run); return;
                        }
                        changed = true; stage = run.stages.get(i);
                    }
                }
            }
            stage = run.stages.get(i);
            if (stage.state() == StageState.RELEASING && set != null && set.allCompleted()) {
                if (run.claims.containsKey(i)) {
                    if (releaseClaimIfReady(run, i, stage, run.plan.stages().get(i), tick)) changed = true;
                } else if (externalRequestsSatisfied(run, i)) {
                    replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.DONE,
                            stage.assignedStation(), stage.deviation(), stage.machineRun(), stage.receipts(), stage.retryCount()));
                    changed = true;
                }
            }
        }
        if (run.safeFinish) run.lastReport = buildCancelReport(run);
        if (changed || run.safeFinish) persist(run);
    }
    private CancelReport buildCancelReport(Run run) {
        String orderId = run.order.orderId();
        LinkedHashSet<String> released = new LinkedHashSet<>(wiring.machines.releasedClaims(orderId));
        released.addAll(run.releasedClaimIds);
        LinkedHashSet<String> unconfirmed = new LinkedHashSet<>();
        LinkedHashSet<String> leftovers = new LinkedHashSet<>();
        for (SliceSet set : run.sliceSets.values()) for (MachineRun active : set.active.values()) {
            if (active.phase() == MachinePhase.DONE || active.phase() == MachinePhase.FAILED) continue;
            leftovers.add(active.runId());
        }
        for (StageRun stage : run.stages) {
            for (Receipt receipt : stage.receipts()) {
                if (receipt.status() == ReceiptStatus.UNCONFIRMED || receipt.status() == ReceiptStatus.STALE)
                    unconfirmed.add(receipt.receiptId());
            }
            if (stage.machineRun().isPresent()) {
                MachineRun machine = stage.machineRun().get();
                if (machine.phase() != MachinePhase.DONE && machine.phase() != MachinePhase.FAILED)
                    leftovers.add(machine.runId());
            }
        }
        LinkedHashSet<String> outstanding = new LinkedHashSet<>(wiring.machines.outstandingOrders(orderId));
        for (Ae2Request request : run.ae2Requests.values())
            if (request.state() != Ae2RequestState.CONFIRMED) outstanding.add("ae2:" + request.requestId());
        for (LpOrder order : run.lpOrders.values())
            if (order.state() != LpOrderState.FULFILLED) outstanding.add("lp:" + order.orderId());
        boolean recovery = !unconfirmed.isEmpty() || !leftovers.isEmpty() || !outstanding.isEmpty();
        return new CancelReport(List.copyOf(released), List.copyOf(unconfirmed), List.copyOf(leftovers),
                List.copyOf(outstanding), recovery);
    }
    /** Latest truthful CancelReport from cancel or emergencyStop; empty report for an unknown order. */
    public CancelReport lastCancelReport(String orderId) {
        synchronized (this) {
            Run run = runs.get(orderId);
            return run == null || run.lastReport == null
                    ? new CancelReport(List.of(), List.of(), List.of(), List.of(), false) : run.lastReport;
        }
    }
    private boolean tryReplan(Run run, long tick, String reason) {
        return requestReplan(run, tick, DriverMachinePort.ReplanNeed.INVENTORY_CHANGED, reason);
    }
    private boolean requestReplan(Run run, long tick, DriverMachinePort.ReplanNeed need, String reason) {
        String label;
        String evidencePrefix;
        if (need == DriverMachinePort.ReplanNeed.PROBABILITY_UNDERPRODUCTION) {
            label = "local_topup";
            if (run.localTopUps >= ReplanTrigger.LOCAL_TOP_UPS) {
                attention(run, "RTS-EXEC-016", "local_topup_budget_exhausted", true); return false;
            }
            run.localTopUps++; evidencePrefix = "local_topup_";
        } else if (need == DriverMachinePort.ReplanNeed.MATERIAL_GAP) {
            label = "material_replan";
            if (run.materialReplans >= ReplanTrigger.MATERIAL_REPLANS) {
                attention(run, "RTS-EXEC-016", "material_replan_budget_exhausted", true); return false;
            }
            run.materialReplans++; evidencePrefix = "material_replan_";
        } else {
            label = "replan";
            if (run.replans >= ReplanTrigger.ORDER_REPLANS) {
                attention(run, "RTS-EXEC-016", "replan_budget_exhausted", true); return false;
            }
            run.replans++; evidencePrefix = "replan_";
        }
        LinkedHashSet<String> seenReceipts = new LinkedHashSet<>();
        List<Receipt> kept = new ArrayList<>();
        for (Receipt receipt : run.retainedReceipts) if (seenReceipts.add(receipt.receiptId())) kept.add(receipt);
        for (StageRun stage : run.stages) for (Receipt receipt : stage.receipts())
            if (seenReceipts.add(receipt.receiptId())) kept.add(receipt);
        run.retainedReceipts = List.copyOf(kept);
        clearPlanWork(run);
        run.order = withState(run.order, OrderState.RECOVERING);
        wiring.evidence.emit(run.order.orderId(), "", "RTS-EXEC-006", evidencePrefix + reason);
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
        run.sliceSets.clear();
        run.plan = submitted; run.stages = sequencer.planStages(submitted, run.order.state());
        if (!run.retainedReceipts.isEmpty() && !run.stages.isEmpty()) {
            StageRun first = run.stages.get(0);
            List<Receipt> combined = new ArrayList<>(run.retainedReceipts);
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            for (Receipt receipt : combined) ids.add(receipt.receiptId());
            for (Receipt receipt : first.receipts()) if (ids.add(receipt.receiptId())) combined.add(receipt);
            replace(run, new StageRun(first.stageIndex(), first.planStageId(), first.planGeneration(), first.state(),
                    first.assignedStation(), first.deviation(), first.machineRun(), combined, first.retryCount()));
        }
        int generation = Math.max(0, (int) Math.min(Integer.MAX_VALUE, submitted.generation()));
        run.order = withProgress(run.order, run.order.confirmedProduced(), OrderState.RUNNING, generation);
        if (run.replans == 0 && priorState == OrderState.PLANNING && !wiring.lifecycle.opened(run.order.scope(), run.order.entryId(), run.order.orderId()))
            { attention(run, "RTS-EXEC-030", "order_binding_rejected", true); return false; }
        persist(run); return false;
    }
    private boolean externalRequestsSatisfied(Run run, int stageIndex) {
        Ae2Request ae2 = run.ae2Requests.get(stageIndex);
        if (ae2 != null && ae2.state() != Ae2RequestState.CONFIRMED) return false;
        LpOrder lp = run.lpOrders.get(stageIndex);
        return lp == null || lp.state() == LpOrderState.FULFILLED;
    }
    private boolean processExternalRequests(Run run, long tick, boolean allowSubmit) {
        String orderId = run.order.orderId();
        for (int i = 0; i < run.stages.size(); i++) {
            StageRun stage = run.stages.get(i);
            PlanStage spec = run.plan.stages().get(i);
            if (stage.state() == StageState.FAILED || stage.state() == StageState.CANCELLED || stage.state() == StageState.DONE) continue;
            if (!run.ae2Requests.containsKey(i)) {
                if (allowSubmit) {
                Optional<Ae2Request> draft = wiring.machines.ae2Draft(spec, run.order, tick);
                if (draft != null && draft.isPresent()) {
                    if (wiring.ae2 == null) { attention(run, "RTS-EXEC-017", "ae2_port_missing", true); return false; }
                    Ae2Request submitted;
                    try { submitted = wiring.ae2.submit(draft.get()); }
                    catch (RuntimeException failure) { attention(run, "RTS-EXEC-008", "ae2_submit_failed", true); return false; }
                    if (submitted == null) { attention(run, "RTS-EXEC-008", "ae2_submit_no_result", true); return false; }
                    run.ae2Requests.put(i, submitted);
                    wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-017", "ae2_submitted:" + submitted.requestId() + ":" + submitted.state());
                }
                }
            } else {
                Ae2Request current = run.ae2Requests.get(i);
                if (current.state() == Ae2RequestState.PARTIAL || current.state() == Ae2RequestState.STORAGE_UNAVAILABLE
                        || current.state() == Ae2RequestState.TIMEOUT) {
                    String rejectCode = current.state() == Ae2RequestState.PARTIAL ? "RTS-EXEC-017"
                            : current.state() == Ae2RequestState.STORAGE_UNAVAILABLE ? "RTS-EXEC-019" : "RTS-EXEC-021";
                    if (wiring.ae2Continuation == null) {
                        attention(run, rejectCode, "ae2_continuation_unavailable", true); return false;
                    }
                    Optional<Ae2Request> continued;
                    try {
                        continued = wiring.ae2Continuation.continueRequest(current.requestId(),
                                current.requestId() + ".r", current.terminalRef(), true);
                    } catch (RuntimeException failure) {
                        attention(run, "RTS-EXEC-017", "ae2_continuation_failed", true); return false;
                    }
                    if (continued == null || continued.isEmpty() || continued.get() == null
                            || continued.get().requestId().equals(current.requestId())) {
                        attention(run, rejectCode, "ae2_continuation_rejected", true); return false;
                    }
                    Ae2Request next = continued.get();
                    run.ae2Requests.put(i, next);
                    wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-017",
                            "ae2_continued:" + current.requestId() + "->" + next.requestId() + ":" + next.state());
                    if (terminalAe2(next.state()) && next.state() != Ae2RequestState.CONFIRMED) {
                        String code = switch (next.state()) {
                            case PERMISSION_DENIED -> "RTS-EXEC-018";
                            case STORAGE_UNAVAILABLE -> "RTS-EXEC-019";
                            case TIMEOUT -> "RTS-EXEC-021";
                            default -> "RTS-EXEC-017";
                        };
                        attention(run, code, "ae2_continuation_" + next.state(), true); return false;
                    }
                    if (next.state() != Ae2RequestState.CONFIRMED) continue;
                    current = next;
                } else if (current.state() != Ae2RequestState.CONFIRMED && terminalAe2(current.state()) == false) {
                    if (wiring.ae2 == null) { attention(run, "RTS-EXEC-017", "ae2_port_missing", true); return false; }
                    Ae2Request polled;
                    try { polled = wiring.ae2.poll(current.requestId()); }
                    catch (RuntimeException failure) { attention(run, "RTS-EXEC-008", "ae2_poll_failed", true); return false; }
                    if (polled != null) { run.ae2Requests.put(i, polled); current = polled; }
                }
                if (terminalAe2(current.state()) && current.state() != Ae2RequestState.CONFIRMED) {
                    String code = switch (current.state()) {
                        case PERMISSION_DENIED -> "RTS-EXEC-018";
                        case STORAGE_UNAVAILABLE -> "RTS-EXEC-019";
                        case WINDOW_INTERRUPTED -> "RTS-EXEC-020";
                        case TIMEOUT -> "RTS-EXEC-021";
                        default -> "RTS-EXEC-017";
                    };
                    attention(run, code, "ae2_request_" + current.state(), true); return false;
                }
            }
            if (!run.lpOrders.containsKey(i)) {
                if (allowSubmit) {
                Optional<LpOrder> draft = wiring.machines.lpDraft(spec, run.order, tick);
                if (draft != null && draft.isPresent()) {
                    if (wiring.lp == null) { attention(run, "RTS-EXEC-021", "lp_port_missing", true); return false; }
                    LpOrder submitted;
                    try { submitted = wiring.lp.submit(draft.get()); }
                    catch (RuntimeException failure) { attention(run, "RTS-EXEC-008", "lp_submit_failed", true); return false; }
                    if (submitted == null) { attention(run, "RTS-EXEC-008", "lp_submit_no_result", true); return false; }
                    if (!submitted.orderId().equals(draft.get().orderId())) {
                        attention(run, "RTS-EXEC-021", "lp_submit_id_mismatch", true); return false;
                    }
                    if (submitted.state() == LpOrderState.RECORDED) {
                        attention(run, "RTS-EXEC-023", "lp_submit_outstanding_unregistered", true); return false;
                    }
                    if (submitted.state() == LpOrderState.STALE) {
                        attention(run, "RTS-EXEC-021", "lp_submit_stale_rejected", true); return false;
                    }
                    if (submitted.state() == LpOrderState.TIMEOUT) {
                        attention(run, "RTS-EXEC-022", "lp_submit_timeout_rejected", true); return false;
                    }
                    run.lpOrders.put(i, submitted);
                    wiring.evidence.emit(orderId, spec.stageId(), "RTS-EXEC-021", "lp_submitted:" + submitted.orderId() + ":" + submitted.state() + ":remaining=" + submitted.remaining());
                }
                }
            } else {
                LpOrder current = run.lpOrders.get(i);
                if (current.state() != LpOrderState.FULFILLED && current.state() != LpOrderState.TIMEOUT && current.state() != LpOrderState.STALE) {
                    if (wiring.lp == null) { attention(run, "RTS-EXEC-021", "lp_port_missing", true); return false; }
                    LpOrder polled;
                    try { polled = wiring.lp.poll(current.orderId()); }
                    catch (RuntimeException failure) { attention(run, "RTS-EXEC-008", "lp_poll_failed", true); return false; }
                    if (polled != null) { run.lpOrders.put(i, polled); current = polled; }
                }
                if (current.state() == LpOrderState.TIMEOUT) { attention(run, "RTS-EXEC-022", "lp_order_TIMEOUT", true); return false; }
                if (current.state() == LpOrderState.STALE) { attention(run, "RTS-EXEC-021", "lp_order_STALE", true); return false; }
            }
        }
        return true;
    }
    private boolean processReplanSignals(Run run, long tick) {
        for (int i = 0; i < run.stages.size(); i++) {
            PlanStage spec = run.plan.stages().get(i);
            DriverMachinePort.ReplanNeed need = wiring.machines.replanNeed(spec, run.order, tick);
            if (need == null || need == DriverMachinePort.ReplanNeed.NONE) continue;
            String eventId = wiring.machines.replanNeedId(spec, run.order, need);
            if (eventId == null || eventId.isBlank()) eventId = "stage:" + i + ":" + need.name();
            if (!run.consumedReplanIds.add(eventId)) continue;
            if (requestReplan(run, tick, need, need.name().toLowerCase(Locale.ROOT))) plan(run, tick);
            return true;
        }
        return false;
    }
    private static boolean terminalAe2(Ae2RequestState state) {
        return state == Ae2RequestState.CONFIRMED || state == Ae2RequestState.TIMEOUT
                || state == Ae2RequestState.STORAGE_UNAVAILABLE || state == Ae2RequestState.PERMISSION_DENIED
                || state == Ae2RequestState.FAILED;
    }
    private MachineRun advanceWithP066(Run run, int index, StageRun stage, PlanStage spec, MachineRun before, long tick) {
        MachineActionExecutor executor = wiring.machines.actionExecutor();
        MachineActionKind kind = switch (before.phase()) {
            case PREPARE -> MachineActionKind.LOAD;
            case LOAD -> MachineActionKind.CONFIGURE;
            case CONFIGURE -> MachineActionKind.START;
            case START -> MachineActionKind.WAIT;
            case WAIT -> MachineActionKind.COLLECT;
            default -> null;
        };
        if (kind == null) return wiring.machines.advance(before, tick);
        StageRun frozen = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(),
                mapPhase(before.phase()), Optional.of(before.stationId()), Optional.empty(), Optional.of(before),
                stage.receipts(), stage.retryCount());
        String actionId = before.runId() + "#p066#" + kind.name();
        Optional<MachineActionRequest> request = wiring.machines.actionRequest(spec, frozen, before, kind, actionId, tick);
        if (request == null || request.isEmpty() || request.get() == null) {
            attention(run, "RTS-EXEC-008", "p066_action_request_missing", true); return null;
        }
        MachineActionResult result;
        try {
            result = switch (kind) {
                case LOAD -> executor.load(request.get());
                case CONFIGURE -> executor.configure(request.get());
                case START -> executor.start(request.get());
                case WAIT -> executor.wait(request.get());
                case COLLECT -> executor.collect(request.get());
            };
        } catch (RuntimeException failure) { attention(run, "RTS-EXEC-008", "p066_action_call_failed", true); return null; }
        if (result == null) { attention(run, "RTS-EXEC-008", "p066_action_result_missing", true); return null; }
        String evidenceCode = result.code().isEmpty() ? "RTS-EXEC-005" : result.code();
        wiring.evidence.emit(run.order.orderId(), spec.stageId(), evidenceCode,
                "p066_action:" + kind + ":" + result.outcome() + ":receipts=" + result.receipts().size());
        if (result.outcome() == ActionOutcome.UNCONFIRMED) {
            attention(run, result.code().isEmpty() ? "RTS-EXEC-008" : result.code(), "p066_action_unconfirmed_no_replay", true); return null;
        }
        if (result.outcome() != ActionOutcome.CONFIRMED && result.outcome() != ActionOutcome.PARTIAL) {
            attention(run, result.code().isEmpty() ? "RTS-EXEC-008" : result.code(), "p066_action_" + result.outcome(), true); return null;
        }
        if (kind == MachineActionKind.COLLECT) run.p066Collects.put(before.runId(), result);
        MachinePhase next = switch (kind) {
            case LOAD -> MachinePhase.LOAD;
            case CONFIGURE -> MachinePhase.CONFIGURE;
            case START -> MachinePhase.START;
            case WAIT -> MachinePhase.WAIT;
            case COLLECT -> MachinePhase.DRAIN;
        };
        return new MachineRun(before.runId(), before.stationId(), before.recipeRef(), before.batches(), next,
                before.claims(), before.outputOwner(), before.expectedOutputs(), before.receivedOutputs(),
                before.receivedExtras(), before.startedTick());
    }
    private boolean collectSlice(Run run, int stageIndex, int sliceIndex, PlanStage spec, StageRun stage,
            MachineRun machine, long tick, SliceSet set) {
        OutputPolicy policy = new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_OBSERVED, TailingsDisposition.RETURN_TO_SOURCE, true, 8, 10);
        CollectionResult result;
        MachineActionResult recordedP066 = run.p066Collects.get(machine.runId());
        if (recordedP066 != null) {
            result = new CollectionResult(true, recordedP066.receipts(), recordedP066.code());
        } else {
            try { result = wiring.machines.collect(machine, policy); }
            catch (RuntimeException failure) { attention(run, "RTS-RES-015", "collection_failed", true); return false; }
        }
        if (result == null) { attention(run, "RTS-RES-015", "collection_missing", true); return false; }
        CollectionCoordinator.Decision decision = collections.evaluate(result, 0);
        if (!decision.needsAttention() && decision.releaseAllowed()) {
            Optional<ReleaseGate.Input> gateInput = wiring.machines.releaseInput(spec, machine, result, policy);
            if (gateInput == null || gateInput.isEmpty() || gateInput.get() == null) {
                attention(run, "RTS-EXEC-008", "p067_release_evidence_missing", true); return false;
            }
            ReleaseGate.Decision gate;
            try { gate = ReleaseGate.evaluate(gateInput.get()); }
            catch (RuntimeException invalid) { attention(run, "RTS-EXEC-011", "p067_release_input_invalid", true); return false; }
            if (gate == null || !gate.canRelease() || !gate.blockerCode().isEmpty()) {
                String code = gate == null || gate.blockerCode().isEmpty() ? "RTS-EXEC-011" : gate.blockerCode();
                String action = gate == null ? "BLOCKED" : gate.recoveryAction();
                attention(run, code, "p067_release_blocked:" + action, true); return false;
            }
            List<Receipt> receipts = new ArrayList<>(stage.receipts());
            Set<String> receiptIds = new HashSet<>();
            for (Receipt receipt : receipts) receiptIds.add(receipt.receiptId());
            for (Receipt receipt : result.receipts()) {
                if (receipt == null || !receiptIds.add(receipt.receiptId())) {
                    attention(run, "RTS-EXEC-012", "duplicate_receipt_evidence", true); return false;
                }
                receipts.add(receipt);
            }
            DriverMachinePort.StageConstraints constraints = wiring.machines.stageConstraints(spec);
            Map<String, Integer> upper = new LinkedHashMap<>();
            for (Map.Entry<com.gtnhrts.rts.api.resource.ResourceKey, Integer> entry : constraints.consumed().entrySet())
                upper.put(entry.getKey().canonical(), entry.getValue());
            Map<String, Integer> observedConsumed = wiring.machines.observedConsumed(spec, machine, result);
            if (observedConsumed == null) { attention(run, "RTS-EXEC-016", "consumed_evidence_missing", true); return false; }
            Map<String, Long> used = new LinkedHashMap<>(run.consumed.getOrDefault(stageIndex, Map.of()));
            for (Map.Entry<String, Integer> entry : observedConsumed.entrySet()) {
                Integer observed = entry.getValue();
                Integer bound = upper.get(entry.getKey());
                if (entry.getKey() == null || observed == null || observed < 0 || bound == null) {
                    attention(run, "RTS-EXEC-016", "consumed_upper_unknown_or_invalid", true); return false;
                }
                long total = used.getOrDefault(entry.getKey(), 0L) + observed;
                if (total > bound) { attention(run, "RTS-EXEC-016", "consumed_upper_exceeded", true); return false; }
                used.put(entry.getKey(), total);
            }
            run.consumed.put(stageIndex, used);
            StageClaim stageClaim = run.claims.get(stageIndex);
            if (!recordOutputClaimEvidence(run, stageIndex, stageClaim, machine, result)) return false;
            set.active.remove(sliceIndex);
            StageRun updated;
            if (set.allCompleted()) {
                if (stageClaim != null) {
                    updated = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.RELEASING,
                            stage.assignedStation(), stage.deviation(), Optional.of(machine), receipts, stage.retryCount());
                    replace(run, updated);
                } else if (!externalRequestsSatisfied(run, stageIndex)) {
                    updated = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.RELEASING,
                            stage.assignedStation(), stage.deviation(), Optional.of(machine), receipts, stage.retryCount());
                    replace(run, updated);
                } else {
                    updated = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.DONE,
                            stage.assignedStation(), stage.deviation(), Optional.of(machine), receipts, stage.retryCount());
                    replace(run, updated);
                }
            } else {
                Optional<MachineRun> representative = firstActive(set);
                StageState state = representative.isPresent() ? mapPhase(representative.get().phase()) : StageState.READY;
                updated = new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), state,
                        stage.assignedStation(), stage.deviation(), representative, receipts, stage.retryCount());
                replace(run, updated);
            }
            long targetDelta = 0L;
            for (Receipt receipt : result.receipts())
                if (receipt.key().equals(run.order.targetKey())
                        && (receipt.status() == ReceiptStatus.CONFIRMED || receipt.status() == ReceiptStatus.PARTIAL))
                    targetDelta += receipt.observed();
            int previousProduced = run.order.confirmedProduced();
            int produced = (int) Math.min(run.order.targetCount(), (long) previousProduced + targetDelta);
            OrderState currentState = run.order.state();
            OrderState progressState = run.safeFinish || currentState == OrderState.PAUSED
                    || currentState == OrderState.NEEDS_ATTENTION || currentState == OrderState.CANCELLED
                    ? currentState : OrderState.RUNNING;
            run.order = withProgress(run.order, produced, progressState, run.order.planGeneration());
            if (produced > previousProduced && !run.safeFinish
                    && !wiring.lifecycle.progress(run.order.scope(), run.order.entryId(), run.order.orderId(), produced))
                { attention(run, "RTS-EXEC-030", "progress_callback_rejected", true); return false; }
            if (set.allCompleted() && stageClaim != null && updated.state() == StageState.RELEASING) {
                if (!releaseClaimIfReady(run, stageIndex, updated, spec, tick)
                        && run.order.state() == OrderState.NEEDS_ATTENTION) return false;
            }
            return true;
        } else {
            replace(run, new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), StageState.COLLECTING, stage.assignedStation(), stage.deviation(), Optional.of(machine), stage.receipts(), stage.retryCount()));
            attention(run, decision.code().isEmpty() ? "RTS-RES-015" : decision.code(), "collection_or_release_blocked", true);
            return false;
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
            if (d.accepted()) {
                run.pauseRequested = true; run.safeFinish = true;
                run.order = withState(run.order, OrderState.NEEDS_ATTENTION);
                run.lastReport = buildCancelReport(run);
                wiring.evidence.emit(orderId, "", d.code(), "emergency_stop_new_actions_halted");
                persist(run);
            }
        }
    }
    @Override public CancelReport cancel(String orderId) {
        synchronized (this) {
            Run run = run(orderId);
            if (run == null) return new CancelReport(List.of(), List.of(), List.of(), List.of(), false);
            checkpoint(run);
            CancelReport truth = buildCancelReport(run);
            DriverCancelPolicy.Decision d = cancels.cancel(run.order, new DriverCancelPolicy.Facts(run.stages,
                    truth.releasedClaims(), truth.inFlightUnconfirmed(), truth.outstandingOrders(), truth.machineLeftovers()));
            if (d.accepted()) {
                run.pauseRequested = true; run.safeFinish = true;
                run.order = withState(run.order, truth.recoveryRequired() ? OrderState.NEEDS_ATTENTION : OrderState.CANCELLED);
                run.lastReport = truth; persist(run);
                wiring.lifecycle.cancelled(run.order.scope(), run.order.entryId(), orderId, truth.recoveryRequired());
                wiring.evidence.emit(orderId, "", "RTS-EXEC-027", "cancel_retains_inflight_no_replay");
                return truth;
            }
            return truth;
        }
    }
}
