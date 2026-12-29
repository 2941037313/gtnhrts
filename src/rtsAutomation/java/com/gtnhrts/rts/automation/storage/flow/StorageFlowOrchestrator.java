package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.ResourceKind;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.ReceiptState;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.storage.TransferPlan;
import com.gtnhrts.rts.api.storage.TransferPolicy;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import com.gtnhrts.rts.api.storage.TransferResult;
import com.gtnhrts.rts.api.storage.TransferStatus;
import com.gtnhrts.rts.api.storage.TransferStep;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowDecision;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowObservation;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.autocore.storage.flow.FlowState;
import com.gtnhrts.rts.autocore.storage.flow.FlowTerminal;
import com.gtnhrts.rts.autocore.storage.flow.StashRecord;
import com.gtnhrts.rts.autocore.storage.flow.StorageFlowPlanner;
import com.gtnhrts.rts.autocore.transfer.plan.SlotLayout;
import com.gtnhrts.rts.autocore.transfer.plan.SlotRule;
import com.gtnhrts.rts.autocore.transfer.plan.TransferDemand;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanRequest;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanResult;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanner;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Per-instruction storage-flow session. P032 supplies the transfer plan, the injected
 * TransferStepRunner owns P042 execution/receipts and this class alone drives ledger updates
 * from those receipts. It never opens windows, clicks, writes world/storage or persists stashes.
 */
public final class StorageFlowOrchestrator {
    @FunctionalInterface
    public interface PlanSource {
        TransferPlanResult plan(TransferPlanRequest request);
    }

    @FunctionalInterface
    public interface Factory {
        StorageFlowOrchestrator create();
    }

    private final RtsServices services;
    private final StorageService storage;
    private final ReservationLedger ledger;
    private final PlayerControl control;
    private final Ticker ticker;
    private final TransferStepRunner runner;
    private final StorageFlowPlanner planner;
    private final PlanSource planSource;

    private FlowRequest request;
    private TaskId taskId;
    private InstructionId instructionId;
    private FlowState state = FlowState.initial();
    private FlowObservation initialObservation;
    private FlowObservation lastObservation;
    private FlowDecision activeMove;
    private TransferPlan activePlan;
    private Object activeRun;
    private final Map<Integer, ReservationId> stepReservations = new TreeMap<>();
    private long activeConfirmed;
    private boolean began;
    private FlowDecision currentDecision;
    private FlowDecision terminalDecision;
    private final Set<ReservationId> evidenceReservations = new LinkedHashSet<>();
    private String lastPlanId = "";

    public StorageFlowOrchestrator(RtsServices services, StorageService storage, ReservationLedger ledger,
            PlayerControl control, Ticker ticker, TransferStepRunner runner) {
        this(services, storage, ledger, control, ticker, runner, new StorageFlowPlanner(), new TransferPlanner()::plan);
    }

    public StorageFlowOrchestrator(RtsServices services, StorageService storage, ReservationLedger ledger,
            PlayerControl control, Ticker ticker, TransferStepRunner runner, StorageFlowPlanner planner,
            PlanSource planSource) {
        this.services = Objects.requireNonNull(services, "services");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.control = Objects.requireNonNull(control, "control");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.planner = Objects.requireNonNull(planner, "planner");
        this.planSource = Objects.requireNonNull(planSource, "planSource");
    }

    public FlowRequest request() {
        return request;
    }

    public FlowState state() {
        return state;
    }

    public FlowDecision currentDecision() {
        return currentDecision;
    }

    public boolean terminal() {
        return terminalDecision != null;
    }

    /** Begin one flow: read same-tick observations, plan, reserve and start the first batch. */
    public FlowDecision begin(FlowRequest request, TaskId taskId, InstructionId instructionId) {
        if (began) {
            throw new IllegalStateException("storage flow session already began");
        }
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(instructionId, "instructionId");
        this.request = request;
        this.taskId = taskId;
        this.instructionId = instructionId;
        this.began = true;
        long now = now();
        this.initialObservation = observeFresh(now);
        this.lastObservation = initialObservation;
        if (!control.canAutoRun()) {
            return finishTerminal("RTS-INT-017", now);
        }
        return planNext(now);
    }

    /** Advance at most one runner tick, apply new receipts and move to the next batch on completion. */
    public FlowDecision tick(long tick) {
        if (!began) {
            throw new IllegalStateException("storage flow session has not begun");
        }
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        if (terminalDecision != null) {
            return terminalDecision;
        }
        if (!control.canAutoRun()) {
            return cancel("RTS-INT-017", tick);
        }
        if (activeRun != null) {
            try {
                runner.advance(activeRun, tick);
            } catch (RuntimeException failure) {
                markUnknown("RTS-RES-017");
                return finishTerminal("RTS-RES-017", tick);
            }
            try {
                applyReceipts(runner.receipts(activeRun), tick);
            } catch (RuntimeException failure) {
                markUnknown("RTS-RES-017");
                return finishTerminal("RTS-RES-017", tick);
            }
            Optional<TransferResult> result;
            try {
                result = runner.result(activeRun);
            } catch (RuntimeException failure) {
                markUnknown("RTS-RES-017");
                return finishTerminal("RTS-RES-017", tick);
            }
            if (result.isEmpty()) {
                if (state.unknown()) {
                    return finishTerminal("RTS-RES-017", tick);
                }
                return currentDecision;
            }
            return finishBatch(result.get(), tick);
        }
        lastObservation = observeFresh(tick);
        return planNext(tick);
    }

    /** Cancel current run (when any); zero confirmed world change is CANCELLED, otherwise PARTIAL. */
    public FlowDecision cancel(String errorCode, long tick) {
        if (!began) {
            throw new IllegalStateException("storage flow session has not begun");
        }
        if (terminalDecision != null) {
            return terminalDecision;
        }
        String code = errorCode == null || errorCode.isBlank() ? "RTS-INT-017" : errorCode;
        if (activeRun != null) {
            try {
                TransferResult cancelled = runner.cancel(activeRun, "rts.automation.storage.flow.cancel." + code, tick);
                try {
                    applyReceipts(runner.receipts(activeRun), tick);
                    if (cancelled != null) {
                        applyReceipts(cancelled.receipts(), tick);
                    }
                } catch (RuntimeException failure) {
                    markUnknown("RTS-RES-017");
                }
                finishBatchLedger(tick, cancelled);
            } catch (RuntimeException failure) {
                markUnknown("RTS-RES-017");
            }
        }
        String terminalCode = state.unknown() ? "RTS-RES-017" : "RTS-INT-017";
        return finishTerminal(terminalCode, tick);
    }

    /**
     * Read-only reconciliation after re-observation. No runner, reservation, ledger or plan
     * write is performed. Full expected placement -> COMPLETED, some observed -> PARTIAL,
     * unchanged -> CANCELLED, contradictory observed direction -> UNCERTAIN.
     */
    public FlowDecision reconcile(FlowRequest request, FlowObservation freshObservation) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(freshObservation, "freshObservation");
        FlowObservation baseline = initialObservation;
        if (baseline == null || !matchesBaseline(request, freshObservation, baseline)) {
            return reconcileByObservedPosition(request, freshObservation);
        }
        long movedObserved = 0;
        long targetTotal = 0;
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
        for (int i = 0; i < request.items().size(); i++) {
            ResourceAmount item = request.items().get(i);
            long initial = stock(baseline.playerInventory(), item.key());
            long fresh = stock(freshObservation.playerInventory(), item.key());
            long delta = request.kind() == FlowKind.FETCH ? fresh - initial : initial - fresh;
            long target = target(request, item);
            targetTotal += target;
            evidence.put(evidenceKey("observed", item.key()), Long.toString(Math.max(0L, delta)));
            evidence.put(evidenceKey("requested", item.key()), Long.toString(target));
            if (delta < 0 || delta > target) {
                return reconcileDecision(request, FlowTerminal.UNCERTAIN, "RTS-RES-017",
                        freshObservation.tick(), evidence);
            }
            movedObserved += delta;
        }
        evidence.put("observed.moved", Long.toString(movedObserved));
        if (movedObserved == 0) {
            return reconcileDecision(request, FlowTerminal.CANCELLED, "RTS-INT-017", freshObservation.tick(),
                    evidence);
        }
        if (movedObserved >= targetTotal) {
            return reconcileDecision(request, FlowTerminal.COMPLETED, "", freshObservation.tick(), evidence);
        }
        return reconcileDecision(request, FlowTerminal.PARTIAL, "RTS-RES-012", freshObservation.tick(), evidence);
    }

    /**
     * Fresh-session reconciliation has no pre-flow baseline. It only compares fresh observed
     * stock with requested/keep amounts and labels that fact position-only; ambiguity is UNCERTAIN.
     */
    private FlowDecision reconcileByObservedPosition(FlowRequest request, FlowObservation fresh) {
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
        evidence.put("reason", "position-only");
        long totalTarget = 0;
        long totalObserved = 0;
        for (int i = 0; i < request.items().size(); i++) {
            ResourceAmount item = request.items().get(i);
            long target = target(request, item);
            long observed;
            if (request.kind() == FlowKind.FETCH) {
                if (!usable(fresh.playerInventory())) {
                    return reconcileDecision(request, FlowTerminal.UNCERTAIN, "RTS-RES-017", fresh.tick(), evidence);
                }
                observed = stock(fresh.playerInventory(), item.key());
            } else if (request.kind() == FlowKind.SURPLUS) {
                if (!usable(fresh.playerInventory())) {
                    return reconcileDecision(request, FlowTerminal.UNCERTAIN, "RTS-RES-017", fresh.tick(), evidence);
                }
                long held = stock(fresh.playerInventory(), item.key());
                observed = Math.max(0L, item.amount() - held);
            } else {
                Long found = observedInDestinations(request, fresh, item.key());
                if (found == null) {
                    return reconcileDecision(request, FlowTerminal.UNCERTAIN, "RTS-RES-017", fresh.tick(), evidence);
                }
                observed = Math.max(0L, found);
            }
            totalTarget += target;
            totalObserved += Math.min(target, Math.max(0L, observed));
            evidence.put(evidenceKey("observed", item.key()), Long.toString(Math.max(0L, observed)));
            evidence.put(evidenceKey("requested", item.key()), Long.toString(target));
        }
        evidence.put("observed.moved", Long.toString(totalObserved));
        if (totalTarget == 0) {
            return reconcileDecision(request, FlowTerminal.COMPLETED, "", fresh.tick(), evidence);
        }
        if (totalObserved >= totalTarget) {
            return reconcileDecision(request, FlowTerminal.COMPLETED, "", fresh.tick(), evidence);
        }
        if (totalObserved == 0) {
            return reconcileDecision(request, FlowTerminal.CANCELLED, "RTS-INT-017", fresh.tick(), evidence);
        }
        return reconcileDecision(request, FlowTerminal.PARTIAL, "RTS-RES-012", fresh.tick(), evidence);
    }

    private static Long observedInDestinations(FlowRequest request, FlowObservation fresh, ResourceKey key) {
        Set<StorageId> destinations = new LinkedHashSet<>();
        if (request.target() != null) destinations.add(request.target());
        for (StashRecord stash : request.stashes()) destinations.add(stash.storage());
        if (destinations.isEmpty()) return null;
        long total = 0L;
        boolean anyObserved = false;
        for (StorageId id : destinations) {
            StorageSnapshot snapshot = snapshot(fresh, id);
            if (snapshot == null || !usable(snapshot)) continue;
            anyObserved = true;
            total += stock(snapshot, key);
        }
        return anyObserved ? total : null;
    }

    /** Fresh same-tick read-only observation through injected StorageService; never cache-backed. */
    public FlowObservation observeFresh(long tick) {
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        StorageRef playerRef = playerRef();
        StorageSnapshot player;
        StorageId playerId;
        if (playerRef == null) {
            playerId = new StorageId("unavailable:player");
            player = new StorageSnapshot(playerId, tick, 0L, Source.PLAYER_INVENTORY, Confidence.UNKNOWN, List.of(),
                    List.of("RTS-RES-003"));
        } else {
            playerId = playerRef.id();
            player = read(playerRef, tick);
            if (player == null) {
                player = new StorageSnapshot(playerId, tick, 0L, Source.PLAYER_INVENTORY, Confidence.UNKNOWN,
                        List.of(), List.of("RTS-RES-003"));
            }
        }
        List<StorageSnapshot> snapshots = new ArrayList<>();
        Set<StorageId> unavailable = new LinkedHashSet<>();
        for (StorageRef ref : storage.knownStorages()) {
            if (ref == null) continue;
            if (ref.id().equals(playerId)) continue;
            StorageSnapshot snapshot = read(ref, tick);
            if (snapshot == null) {
                unavailable.add(ref.id());
            } else {
                snapshots.add(snapshot);
                if (snapshot.confidence() == Confidence.UNKNOWN || snapshot.confidence() == Confidence.ESTIMATED) {
                    unavailable.add(ref.id());
                }
            }
        }
        return new FlowObservation(tick, snapshots, player, unavailable);
    }

    private StorageSnapshot read(StorageRef ref, long tick) {
        try {
            return storage.snapshot(ref);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private StorageRef playerRef() {
        List<StorageRef> known = storage.knownStorages();
        if (known == null) return null;
        for (StorageRef ref : known) {
            if (ref == null) continue;
            String provider = ref.providerId();
            if ("vanilla.player".equals(provider) || "player.inventory".equals(provider)
                    || ref.id().value().contains("/player/")) {
                return ref;
            }
        }
        return null;
    }

    private FlowDecision planNext(long tick) {
        FlowDecision decision = planner.next(request, state, lastObservation);
        if (decision.kind() == FlowDecision.Kind.DONE) {
            return finishTerminalAfterPlanner(decision, tick);
        }
        currentDecision = decision;
        activeMove = decision;
        activeConfirmed = 0L;
        stepReservations.clear();
        if (state.batchIndex() >= request.constraints().maxBatches()) {
            return finishTerminal("RTS-RES-016", tick);
        }
        List<FlowDecision> attempts = new ArrayList<>();
        attempts.add(decision);
        if (request.kind() == FlowKind.STASH && request.target() == null) {
            for (StorageId source : request.sources()) {
                if (!source.equals(decision.to()) && alternateTarget(lastObservation, source)) {
                    attempts.add(retarget(decision, source));
                }
            }
        }
        if (request.kind() == FlowKind.RETURN && request.target() != null
                && !request.target().equals(decision.to()) && alternateTarget(lastObservation, request.target())) {
            attempts.add(retarget(decision, request.target()));
        }
        TransferPlanResult planResult = null;
        TransferPlanResult firstFailure = null;
        for (FlowDecision attempt : attempts) {
            TransferPlanResult candidate;
            try {
                candidate = planSource.plan(buildPlanRequest(attempt, lastObservation, tick));
            } catch (RuntimeException unavailable) {
                continue;
            }
            if (candidate == null) continue;
            if (firstFailure == null) firstFailure = candidate;
            if (candidate.plan() != null && !candidate.plan().steps().isEmpty()
                    && (candidate.complete() || request.constraints().allowPartial())) {
                planResult = candidate;
                decision = attempt;
                currentDecision = attempt;
                activeMove = attempt;
                break;
            }
        }
        if (planResult == null) {
            String failureCode = firstFailure == null || firstFailure.issues().isEmpty() ? "RTS-RES-003"
                    : firstFailure.issues().get(0).code();
            return finishTerminal(failureCode, tick);
        }
        TransferPlan plan = planResult == null ? null : planResult.plan();
        activePlan = plan;
        lastPlanId = plan.planId();
        try {
            if (request.kind() == FlowKind.FETCH) {
                for (TransferStep step : plan.steps()) {
                    if (stepReservations.containsKey(step.index())) continue;
                    ReservationRequest reserveRequest = new ReservationRequest(taskId, ReservationKind.STOCK,
                            MatchMode.EXACT, new ResourceAmount(step.key(), step.amount(), step.key().unit()),
                            step.from(), step.key().unit() == com.gtnhrts.rts.api.resource.Unit.MB
                                    || request.constraints().wholeContainerOnly(), 0L);
                    ReservationId id = ledger.reserve(reserveRequest, tick).id();
                    stepReservations.put(step.index(), id);
                    evidenceReservations.add(id);
                }
            } else {
                // One instruction has exactly one in-flight note per resource key; a multi-step
                // plan (e.g. a deposit into a partial stack split across two slots) must be
                // summed per key, otherwise the second note conflicts (RTS-RES-010).
                LinkedHashMap<ResourceKey, Long> inFlightByKey = new LinkedHashMap<>();
                for (TransferStep step : plan.steps()) {
                    inFlightByKey.merge(step.key(), step.amount(), Long::sum);
                }
                for (Map.Entry<ResourceKey, Long> inFlight : inFlightByKey.entrySet()) {
                    ledger.noteInFlight(instructionId, inFlight.getKey(), inFlight.getValue(), tick);
                }
            }
        } catch (ReservationDeniedException denied) {
            cleanStartedBatchOnFailure(tick);
            return finishTerminal(denied.errorCode() == null || denied.errorCode().isBlank() ? "RTS-RES-017"
                    : denied.errorCode(), tick);
        } catch (RuntimeException failure) {
            cleanStartedBatchOnFailure(tick);
            markUnknown("RTS-RES-017");
            return finishTerminal("RTS-RES-017", tick);
        }
        try {
            activeRun = runner.start(plan, tick);
            if (activeRun == null) throw new IllegalStateException("runner returned null handle");
        } catch (RuntimeException failure) {
            cleanStartedBatchOnFailure(tick);
            return finishTerminal("RTS-INT-016", tick);
        }
        return decision;
    }

    private void cleanStartedBatchOnFailure(long tick) {
        try {
            if (request.kind() == FlowKind.FETCH) {
                releaseReserved(tick);
            } else {
                ledger.clearInFlight(instructionId, tick);
            }
        } catch (RuntimeException ignored) {
            markUnknown("RTS-RES-017");
        }
    }

    private FlowDecision finishBatch(TransferResult result, long tick) {
        try {
            applyReceipts(result.receipts(), tick);
        } catch (RuntimeException failure) {
            markUnknown("RTS-RES-017");
        }
        try {
            applyReceipts(runner.receipts(activeRun), tick);
        } catch (RuntimeException failure) {
            markUnknown("RTS-RES-017");
        }
        if (result.status() == TransferStatus.UNCERTAIN || hasUnconfirmed(runner.receipts(activeRun))
                || hasUnconfirmed(result.receipts())) {
            markUnknown("RTS-RES-017");
        }
        String code = result.errorCode() == null ? "" : result.errorCode();
        if (!state.unknown() && (result.status() == TransferStatus.COMPLETED || result.status() == TransferStatus.PARTIAL)) {
            finishBatchLedger(tick, result);
            if (state.unknown()) {
                return finishTerminal("RTS-RES-017", tick);
            }
            activeRun = null;
            activePlan = null;
            activeConfirmed = 0L;
            stepReservations.clear();
            state = new FlowState(state.batchIndex() + 1, state.confirmed(), state.residual(), state.stashes(),
                    state.appliedReceiptIds(), state.anyWorldChange(), state.unknown(), state.lastErrorCode());
            lastObservation = observeFresh(tick);
            return planNext(tick);
        }
        if (!state.unknown()) {
            finishBatchLedger(tick, result);
        }
        if (state.unknown()) {
            return finishTerminal("RTS-RES-017", tick);
        }
        if (code.isEmpty()) {
            code = result.status() == TransferStatus.CANCELLED ? "RTS-INT-017"
                    : result.status() == TransferStatus.FAILED ? "RTS-RES-017" : "RTS-RES-012";
        }
        return finishTerminal(code, tick);
    }

    private void finishBatchLedger(long tick, TransferResult result) {
        if (state.unknown()) return;
        try {
            if (request.kind() == FlowKind.FETCH) {
                for (ReservationId id : stepReservations.values()) {
                    Optional<Reservation> found = ledger.findReservation(id);
                    if (found.isEmpty()) continue;
                    Reservation reservation = found.get();
                    long unused = Math.max(0L, reservation.remaining() - reservation.loadedAmount());
                    if (unused > 0) {
                        ledger.release(id, unused, "rts.automation.storage.flow.release.unused", tick);
                    }
                }
            } else {
                if (request.kind() != FlowKind.STASH && activeConfirmed > 0
                        && !request.reservationIds().isEmpty()) {
                    confirmExplicit(activeConfirmed, tick);
                }
                ledger.clearInFlight(instructionId, tick);
            }
        } catch (ReservationDeniedException denied) {
            markUnknown("RTS-RES-017");
        } catch (RuntimeException failure) {
            markUnknown("RTS-RES-017");
        }
    }

    private void confirmExplicit(long amount, long tick) {
        long left = amount;
        for (ReservationId id : request.reservationIds()) {
            if (left <= 0 || state.unknown()) return;
            Optional<Reservation> found = ledger.findReservation(id);
            if (found.isEmpty()) continue;
            long take = Math.min(left, found.get().remaining());
            if (take <= 0) continue;
            ledger.confirm(id, take, tick);
            left -= take;
        }
    }

    private void releaseReserved(long tick) {
        for (ReservationId id : stepReservations.values()) {
            try {
                Optional<Reservation> found = ledger.findReservation(id);
                if (found.isPresent() && found.get().remaining() > 0) {
                    ledger.release(id, found.get().remaining(), "rts.automation.storage.flow.release.start-failed",
                            tick);
                }
            } catch (RuntimeException ignored) {
                // The exception path is already terminal; the ledger remains authoritative.
            }
        }
        stepReservations.clear();
    }

    private void applyReceipts(List<TransferReceipt> receipts, long tick) {
        for (TransferReceipt receipt : receipts) {
            if (state.appliedReceiptIds().contains(receipt.receiptId())) continue;
            LinkedHashMap<String, Long> confirmed = new LinkedHashMap<>(state.confirmed());
            long added = receipt.confirmedAmount();
            if (added > 0) {
                confirmed.merge(receipt.key().canonical(), added, Long::sum);
            }
            LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
            boolean unknown = state.unknown();
            String lastError = state.lastErrorCode();
            try {
                if (request.kind() == FlowKind.FETCH) {
                    ReservationId reservation = stepReservations.get(receipt.stepIndex());
                    if (reservation != null) {
                        if ((receipt.state() == ReceiptState.CONFIRMED || receipt.state() == ReceiptState.PARTIAL)
                                && added > 0) {
                            ledger.markLoaded(reservation, added, tick);
                        }
                        if (receipt.lostAmount() > 0
                                && (receipt.state() == ReceiptState.LOST || receipt.state() == ReceiptState.PARTIAL)) {
                            ledger.markLost(reservation, receipt.lostAmount(),
                                    "rts.automation.storage.flow.lost", tick);
                        }
                    }
                }
            } catch (ReservationDeniedException denied) {
                unknown = true;
                lastError = "RTS-RES-017";
            } catch (RuntimeException failure) {
                unknown = true;
                lastError = "RTS-RES-017";
            }
            if (receipt.state() == ReceiptState.UNCONFIRMED) {
                unknown = true;
                lastError = "RTS-RES-017";
            }
            List<StashRecord> stashes = new ArrayList<>(state.stashes());
            if (request.kind() == FlowKind.STASH && added > 0 && activeMove != null
                    && (receipt.state() == ReceiptState.CONFIRMED || receipt.state() == ReceiptState.PARTIAL)) {
                String stashId = "stash-" + Integer.toUnsignedString(
                        Objects.hash(request.flowId(), state.batchIndex(), receipt.receiptId()), 16);
                stashes.add(new StashRecord(stashId, activeMove.to(), receipt.key(), added, -1,
                        receipt.observedAtTick()));
                evidence.put("stash.id", stashId);
            }
            List<String> applied = new ArrayList<>(state.appliedReceiptIds());
            applied.add(receipt.receiptId());
            boolean changed = state.anyWorldChange() || added > 0 || receipt.lostAmount() > 0
                    || receipt.state() == ReceiptState.CONFIRMED || receipt.state() == ReceiptState.PARTIAL
                    || receipt.state() == ReceiptState.LOST;
            activeConfirmed += added;
            state = new FlowState(state.batchIndex(), confirmed, state.residual(), stashes, applied, changed, unknown,
                    lastError);
        }
    }

    private static boolean hasUnconfirmed(List<TransferReceipt> receipts) {
        for (TransferReceipt receipt : receipts) {
            if (receipt.state() == ReceiptState.UNCONFIRMED) return true;
        }
        return false;
    }

    private void markUnknown(String code) {
        state = new FlowState(state.batchIndex(), state.confirmed(), state.residual(), state.stashes(),
                state.appliedReceiptIds(), state.anyWorldChange(), true, code);
    }

    private FlowDecision finishTerminalAfterPlanner(FlowDecision done, long tick) {
        FlowDecision decorated = decorate(done);
        currentDecision = decorated;
        terminalDecision = decorated;
        activeRun = null;
        activePlan = null;
        return decorated;
    }

    private FlowDecision finishTerminal(String errorCode, long tick) {
        String code = errorCode == null ? "" : errorCode;
        if (state.unknown() && code.isEmpty()) code = "RTS-RES-017";
        LinkedHashMap<String, Long> confirmed = new LinkedHashMap<>(state.confirmed());
        LinkedHashMap<String, Long> residual = new LinkedHashMap<>();
        for (int i = 0; i < request.items().size(); i++) {
            ResourceAmount item = request.items().get(i);
            confirmed.putIfAbsent(item.key().canonical(), 0L);
            residual.put(item.key().canonical(),
                    Math.max(0L, target(request, item) - confirmed.get(item.key().canonical())));
        }
        state = new FlowState(state.batchIndex(), confirmed, residual, state.stashes(), state.appliedReceiptIds(),
                state.anyWorldChange(), state.unknown(), code.isEmpty() ? state.lastErrorCode() : code);
        FlowDecision done = planner.finish(request, state, code, tick);
        return finishTerminalAfterPlanner(done, tick);
    }

    private FlowDecision decorate(FlowDecision decision) {
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>(decision.evidence());
        for (ResourceAmount item : request.items()) {
            String key = item.key().canonical();
            long got = state.confirmed().getOrDefault(key, 0L);
            evidence.put(evidenceKey("requested", item.key()), Long.toString(target(request, item)));
            evidence.put(evidenceKey("confirmed", item.key()), Long.toString(got));
            evidence.put(evidenceKey("residual", item.key()),
                    Long.toString(Math.max(0L, target(request, item) - got)));
        }
        evidence.put("flow.id", request.flowId());
        evidence.put("flow.kind", request.kind().name());
        evidence.put("batch.index", Integer.toString(state.batchIndex()));
        evidence.put("plan.id", lastPlanId);
        if (!decision.errorCode().isEmpty()) {
            evidence.put("error", decision.errorCode());
        }
        for (ReservationId id : evidenceReservations) {
            evidence.put("reserve." + id.canonical(), "reserved");
        }
        for (ReservationId id : request.reservationIds()) {
            evidence.put("reserve." + id.canonical(), "explicit");
        }
        for (String receiptId : state.appliedReceiptIds()) {
            evidence.put("receipt." + receiptId, "applied");
        }
        for (StashRecord stash : state.stashes()) {
            evidence.put("stash." + stash.stashId(), stash.storage().value() + "|" + stash.amount() + "|"
                    + evidenceToken(stash.key()));
        }
        if (request.kind() == FlowKind.RETURN) {
            LinkedHashMap<String, Long> prior = new LinkedHashMap<>();
            for (StashRecord stash : request.stashes()) {
                String canonical = stash.key().canonical();
                long before = prior.getOrDefault(canonical, 0L);
                prior.put(canonical, before + stash.amount());
                long done = state.confirmed().getOrDefault(canonical, 0L);
                long returned = Math.max(0L, Math.min(stash.amount(), done - before));
                if (returned > 0) {
                    evidence.put("stash." + stash.stashId() + ".returned", Long.toString(returned));
                }
            }
        }
        evidence.put("world.changed", Boolean.toString(state.anyWorldChange()));
        evidence.put("unknown", Boolean.toString(state.unknown()));
        evidence.put("stashes.count", Integer.toString(state.stashes().size()));
        return new FlowDecision(decision.kind(), decision.from(), decision.to(), decision.item(), decision.amount(),
                decision.constraints(), decision.terminal(), decision.errorCode(), evidence);
    }

    /** Stable evidence token without NBT details or player coordinates. */
    static String evidenceToken(ResourceKey key) {
        if (key instanceof com.gtnhrts.rts.api.resource.ItemKey item) {
            return item.itemId().replace(':', '.') + "@" + item.meta()
                    + (item.normalizedNbt().isEmpty() ? "" : "."
                    + Integer.toUnsignedString(item.normalizedNbt().hashCode(), 16));
        }
        if (key instanceof com.gtnhrts.rts.api.resource.FluidKey fluid) {
            return fluid.fluidName().replace(':', '.')
                    + (fluid.normalizedNbt().isEmpty() ? "" : "."
                    + Integer.toUnsignedString(fluid.normalizedNbt().hashCode(), 16));
        }
        return "resource." + Integer.toUnsignedString(key.canonical().hashCode(), 16);
    }

    static String evidenceKey(String suffix, ResourceKey key) {
        return "item." + evidenceToken(key) + "." + suffix;
    }

    private static boolean alternateTarget(FlowObservation observation, StorageId id) {
        StorageSnapshot snapshot = snapshot(observation, id);
        if (!usable(snapshot)) return false;
        if (snapshot.id().equals(observation.playerInventory().id())) return false;
        return snapshot.source() != Source.PLAYER_INVENTORY && snapshot.source() != Source.AE2_TERMINAL
                && snapshot.source() != Source.LP_REQUEST_TABLE && snapshot.source() != Source.CACHE
                && snapshot.source() != Source.INFERRED;
    }

    private static FlowDecision retarget(FlowDecision move, StorageId to) {
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>(move.evidence());
        evidence.put("fallback.target", to.value());
        return new FlowDecision(FlowDecision.Kind.MOVE, move.from(), to, move.item(), move.amount(),
                move.constraints(), null, "", evidence);
    }

    private TransferPlanRequest buildPlanRequest(FlowDecision move, FlowObservation observation, long tick) {
        StorageSnapshot from = snapshot(observation, move.from());
        StorageSnapshot to = snapshot(observation, move.to());
        if (from == null || to == null) throw new IllegalArgumentException("move endpoint snapshot missing");
        String planId = request.flowId() + ":" + state.batchIndex();
        SlotLayout fromLayout = layout(from, move.item(), false, move.amount());
        SlotLayout toLayout = layout(to, move.item(), true, move.amount());
        LinkedHashMap<ResourceKey, Integer> maxStack = new LinkedHashMap<>();
        if (move.item().kind() == ResourceKind.ITEM) {
            maxStack.put(move.item(), (int) Math.min(Integer.MAX_VALUE, Math.max(1L, move.amount())));
        }
        LinkedHashMap<ResourceKey, Long> keep = new LinkedHashMap<>();
        FlowConstraints constraints = request.constraints();
        TransferPolicy policy = new TransferPolicy(MatchMode.EXACT, constraints.allowPartial(),
                constraints.wholeStackOnly(), constraints.wholeContainerOnly(), 64, 200);
        return new TransferPlanRequest(planId, ref(from), ref(to), from, to, fromLayout, toLayout,
                List.of(new TransferDemand(move.item(), move.amount())), policy, maxStack, keep,
                from.id().equals(observation.playerInventory().id()),
                to.id().equals(observation.playerInventory().id()), tick);
    }

    /**
     * Minimal P032 layout view from observed entries plus one synthetic destination slot sized
     * to the requested amount. It is deliberately not a full world slot layout; callers needing
     * exact real capacities should inject their P032 PlanSource/layout provider.
     */
    private static SlotLayout layout(StorageSnapshot snapshot, ResourceKey item, boolean destination, long need) {
        List<SlotRule> rules = new ArrayList<>();
        int maxIndex = -1;
        for (StorageEntry entry : snapshot.entries()) {
            int index = entry.slot().index();
            if (index < 0) continue;
            maxIndex = Math.max(maxIndex, index);
            long capacity = entry.slotCapacity() > 0 ? entry.slotCapacity()
                    : Math.max(1L, entry.amount() + (entry.key().canonical().equals(item.canonical()) ? need : 0L));
            rules.add(new SlotRule(index, entry.key().kind(),
                    (int) Math.min(Integer.MAX_VALUE, capacity), true, true));
        }
        if (destination) {
            rules.add(new SlotRule(maxIndex + 1, item.kind(),
                    (int) Math.min(Integer.MAX_VALUE, Math.max(1L, need)), true, true));
        }
        return new SlotLayout(snapshot.id(), snapshot.observedAt(), snapshot.revision(), snapshot.confidence(), rules);
    }

    private static StorageRef ref(StorageSnapshot snapshot) {
        String provider = switch (snapshot.source()) {
            case PLAYER_INVENTORY -> "vanilla.player";
            case AE2_TERMINAL -> "ae2.terminal";
            case LP_REQUEST_TABLE -> "lp.request_table";
            default -> snapshot.source().name().toLowerCase(java.util.Locale.ROOT);
        };
        return new StorageRef(snapshot.id(), provider);
    }

    private static StorageSnapshot snapshot(FlowObservation observation, StorageId id) {
        if (observation.unavailable().contains(id)) return null;
        if (id.equals(observation.playerInventory().id())) return observation.playerInventory();
        for (StorageSnapshot snapshot : observation.storages()) {
            if (id.equals(snapshot.id())) return snapshot;
        }
        return null;
    }

    private static boolean matchesBaseline(FlowRequest request, FlowObservation fresh, FlowObservation baseline) {
        return baseline.playerInventory().id().equals(fresh.playerInventory().id());
    }

    private static boolean usable(StorageSnapshot snapshot) {
        return snapshot != null && (snapshot.confidence() == Confidence.CONFIRMED
                || snapshot.confidence() == Confidence.OBSERVED);
    }

    private static long stock(StorageSnapshot snapshot, ResourceKey key) {
        if (!usable(snapshot)) return 0L;
        long total = 0L;
        for (StorageEntry entry : snapshot.entries()) {
            if (entry.key().canonical().equals(key.canonical())
                    && (entry.confidence() == Confidence.CONFIRMED || entry.confidence() == Confidence.OBSERVED)) {
                total += entry.amount();
            }
        }
        return total;
    }

    private static long target(FlowRequest request, ResourceAmount item) {
        if (request.kind() != FlowKind.SURPLUS) return item.amount();
        for (int i = 0; i < request.items().size(); i++) {
            if (request.items().get(i).key().canonical().equals(item.key().canonical())) {
                return Math.max(0L, item.amount() - request.keepAmounts().get(i));
            }
        }
        return item.amount();
    }

    private FlowDecision reconcileDecision(FlowRequest request, FlowTerminal terminal, String code, long tick,
            Map<String, String> evidence) {
        LinkedHashMap<String, String> copy = new LinkedHashMap<>(evidence);
        copy.put("flow.id", request.flowId());
        copy.put("flow.kind", request.kind().name());
        copy.put("reconcile", "read-only");
        FlowDecision decision = new FlowDecision(FlowDecision.Kind.DONE, null, null, null, 0L, request.constraints(),
                terminal, code, copy);
        currentDecision = decision;
        return decision;
    }

    private long now() {
        return Math.max(0L, ticker.tick());
    }
}
