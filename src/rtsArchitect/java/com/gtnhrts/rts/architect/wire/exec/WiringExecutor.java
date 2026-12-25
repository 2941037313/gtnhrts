package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WirePiece;
import com.gtnhrts.rts.archcore.wire.model.WireRuleCheck;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import com.gtnhrts.rts.archcore.wire.model.WireEndpointValidator;
import com.gtnhrts.rts.archcore.wire.router.WireCostModel;
import com.gtnhrts.rts.archcore.wire.router.WireRoutingPlanner;
import com.gtnhrts.rts.archcore.wire.router.WireWaypoints;
import com.gtnhrts.rts.api.build.BuildDriver;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.LoadState;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringRouter;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Per-task main-thread state machine. All world effects are P046 automation.place intents. */
public final class WiringExecutor {
    private static final int SNAPSHOT_RADIUS = 32;
    private static final int PLACE_TIMEOUT_TICKS = 100;
    private final WiringRouter router;
    private final WireTypeCatalog catalog;
    private final WorldQuery query;
    private final ProtectionPolicy protection;
    private final WireMaterialPort materials;
    private final WireLoadVerifier loadVerifier;
    private final WireSignalReader signals;
    private TaskId taskId;
    private WireExecRequest request;
    private WireRoute route;
    private WirePlacementPlan plan;
    private WireExecPhase phase = WireExecPhase.PREFLIGHT;
    private boolean terminal;
    private boolean paused;
    private boolean cancelled;
    private long lastTick;
    private long boundRevision;
    private int nextIndex;
    private InstructionId activeId;
    private int activeIndex = -1;
    private int retriesUsed;
    private long retryNotBefore;
    private long lastInstructionFailureTick = Long.MIN_VALUE;
    private final List<GridPos> placed = new ArrayList<>();
    private final List<GridPos> verified = new ArrayList<>();
    private final LinkedHashMap<ItemKey, Integer> withdrawn = new LinkedHashMap<>();
    private final LinkedHashMap<ItemKey, Integer> used = new LinkedHashMap<>();
    private Map<ItemKey, Integer> leftover = Map.of();
    private Map<GridPos, LoadState> loadStates = Map.of();
    private boolean loadVerified;
    private WireExecReceipt receipt;
    private String routeHash = "";

    public WiringExecutor(WiringRouter router, WireTypeCatalog catalog, WorldQuery query,
            ProtectionPolicy protection, WireMaterialPort materials, WireLoadVerifier loadVerifier,
            WireSignalReader signals) {
        this.router = Objects.requireNonNull(router, "router");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.query = Objects.requireNonNull(query, "query");
        this.protection = Objects.requireNonNull(protection, "protection");
        this.materials = Objects.requireNonNull(materials, "materials");
        this.loadVerifier = Objects.requireNonNull(loadVerifier, "loadVerifier");
        this.signals = Objects.requireNonNull(signals, "signals");
    }

    public WireExecPhase phase() { return phase; }
    public Optional<WireExecReceipt> receipt() { return Optional.ofNullable(receipt); }
    public Optional<WireRoute> route() { return Optional.ofNullable(route); }
    public boolean terminal() { return terminal; }

    /** Driver recovery entry for a fresh process instance; only primes the decoded request. */
    WiringExecutor recoveryOnly(WireExecRequest decoded) {
        this.request = Objects.requireNonNull(decoded, "decoded");
        return this;
    }

    private WireWorldView readView(GridPos center) {
        return new WireWorldView(query, request.spec().dimension(), center, SNAPSHOT_RADIUS, signals);
    }
    private GridPos center() {
        return route != null && !route.path().isEmpty() ? route.path().get(0)
                : request.spec().endpoints().get(0).pos();
    }

    public WireExecReceipt start(TaskContext c, WireExecRequest execRequest) {
        Objects.requireNonNull(c, "taskContext");
        Objects.requireNonNull(execRequest, "execRequest");
        if (receipt != null) return receipt;
        taskId = c.taskId();
        request = execRequest;
        lastTick = c.tick();
        WiringSpec spec = request.spec();
        if (catalog.find(spec.family(), spec.cableId()).isEmpty()) {
            return finish(c, WireExecOutcome.FAILED, WireExecCodes.UNSUPPORTED, null, "unsupported-wire-type");
        }
        WireRuleCheck endpointCheck = WireEndpointValidator.check(spec, catalog);
        if (!endpointCheck.valid()) {
            WireRuleIssue issue = endpointCheck.primary();
            return finish(c, WireExecOutcome.FAILED, issue.code(), issue.pos(), issue.detail());
        }
        WireWorldView view = readView(center());
        if (view.snapshot() == null || view.revision() <= 0L) {
            return finish(c, WireExecOutcome.FAILED, WireExecCodes.NO_ROUTE, null, "world-snapshot-unavailable");
        }
        if (request.expectedRevision() > 0L && view.revision() != request.expectedRevision()) {
            return finish(c, WireExecOutcome.FAILED, WireExecCodes.STALE, null, "opening-revision-mismatch");
        }
        boundRevision = view.revision();
        WireResult routed;
        try {
            routed = route(spec, view, CancelToken.none());
        } catch (RuntimeException unavailable) {
            return finish(c, WireExecOutcome.FAILED, WireExecCodes.NO_ROUTE, null, "routing-failed");
        }
        if (routed == null) return finish(c, WireExecOutcome.FAILED, WireExecCodes.NO_ROUTE, null, "router-null");
        if (routed.route().isEmpty()) {
            return finish(c, WireExecOutcome.FAILED, routed.failureCode(), routed.failureAt(),
                    routed.detail() == null ? "route-failed" : routed.detail());
        }
        route = routed.route().get();
        if (route.path().isEmpty()) {
            return finish(c, WireExecOutcome.FAILED, WireExecCodes.NO_ROUTE, null, "empty-route");
        }
        routeHash = "wire-" + Integer.toHexString((spec.wiringId() + "|" + spec.cableId() + "|"
                + route.path() + "|" + route.materialCost()).hashCode());
        WirePlacementPlanner.PlanResult planned = WirePlacementPlanner.plan(spec, route, catalog, view);
        if (!planned.ok()) {
            WireRuleIssue issue = planned.issues().get(0);
            return finish(c, WireExecOutcome.FAILED, issue.code(), issue.pos(), issue.detail());
        }
        plan = planned.plan();
        phase = WireExecPhase.PREFLIGHT;
        for (WireEndpoint endpoint : spec.endpoints()) {
            GridPos port = com.gtnhrts.rts.archcore.wire.model.WireConnections.neighbor(endpoint.pos(), endpoint.side());
            if (!view.loaded(port)) return finish(c, WireExecOutcome.FAILED, WireExecCodes.INVALID, endpoint.pos(),
                    "endpoint-port-unreadable");
        }
        for (WirePlacementStep step : plan.placements()) {
            String denied = protectionCode(step.pos(), view.revision());
            if (denied != null) return finish(c, WireExecOutcome.FAILED, denied, step.pos(), "preflight-protection");
        }
        phase = WireExecPhase.SUPPLY;
        WireMaterialPort.PrepareResult prepared;
        try {
            prepared = materials.prepare(request, requiredMaterials());
        } catch (RuntimeException unavailable) {
            return finish(c, WireExecOutcome.FAILED, WireExecCodes.BLOCKED, null, "material-prepare-error");
        }
        if (prepared == null) return finish(c, WireExecOutcome.FAILED, WireExecCodes.BLOCKED, null, "material-null");
        withdrawn.putAll(prepared.withdrawn());
        if (!prepared.ready()) {
            String code = prepared.shortage() > 0 ? WireExecCodes.SHORTAGE : WireExecCodes.BLOCKED;
            return finish(c, WireExecOutcome.FAILED, code, null, prepared.shortage() > 0
                    ? "material-shortage" : "material-not-ready");
        }
        phase = WireExecPhase.HAND;
        return null;
    }

    private WireResult route(WiringSpec spec, WireWorldView view, CancelToken cancel) {
        if (request.via().isEmpty()) return router.route(spec, view, cancel);
        WireRoutingPlanner planner = new WireRoutingPlanner(WireCostModel.standard(), catalog);
        return planner.route(spec, new WireWaypoints(request.via()), view, cancel);
    }

    /** Materials are charged only for cells actually requiring a new placement, never reused/matched cells. */
    private Map<ItemKey, Integer> requiredMaterials() {
        LinkedHashMap<ItemKey, Integer> required = new LinkedHashMap<>();
        for (WirePlacementStep step : plan.placements()) {
            required.merge(step.itemToken(), 1, Integer::sum);
        }
        return Collections.unmodifiableMap(required);
    }

    private String protectionCode(GridPos pos, long revision) {
        if (protection == null) return WireExecCodes.BLOCKED;
        ProtectionVerdict verdict;
        try {
            verdict = protection.check(pos, "PLACE", revision);
        } catch (RuntimeException unavailable) {
            return WireExecCodes.PROTECTION_UNKNOWN;
        }
        if (verdict == null || verdict.decision() == null || verdict.decision() == ProtectionDecision.UNKNOWN) {
            return WireExecCodes.PROTECTION_UNKNOWN;
        }
        if (verdict.decision() != ProtectionDecision.ALLOW) return WireExecCodes.PROTECTION_DENY;
        return null;
    }

    public void onTick(TaskContext c) {
        if (terminal || receipt != null || request == null || paused || cancelled) return;
        lastTick = c.tick();
        if (activeId != null) return;
        if (retriesUsed > 0 && c.tick() < retryNotBefore) return;
        WirePlacementStep step = nextPlacement();
        if (step == null) {
            verifyAndFinish(c);
            return;
        }
        WireWorldView view = readView(center());
        if (view.snapshot() == null || view.revision() < boundRevision) {
            finish(c, WireExecOutcome.FAILED, WireExecCodes.STALE, step.pos(), "revision-regressed");
            return;
        }
        boundRevision = view.revision();
        String denied = protectionCode(step.pos(), view.revision());
        if (denied != null) {
            finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL, denied, step.pos(),
                    "placement-protection");
            return;
        }
        if (!view.loaded(step.pos())) {
            finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL,
                    WireExecCodes.UNLOADED, step.pos(), "target-unloaded");
            return;
        }
        int bit = 1 << step.face().ordinal();
        // The support cell is clicked at its face toward the placement target.
        if (!view.loaded(step.support())) {
            finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL,
                    WireExecCodes.NO_ROUTE, step.pos(), "support-unavailable");
            return;
        }
        phase = WireExecPhase.HAND;
        WireMaterialPort.HandResult hand;
        try {
            hand = materials.ensureHand(request, step.itemToken());
        } catch (RuntimeException unavailable) {
            hand = WireMaterialPort.HandResult.unsupported();
        }
        if (hand == null || !hand.ready()) {
            String reason = hand == null || hand.blockedReason() == null || hand.blockedReason().isBlank()
                    ? WireExecCodes.NEED_SHARED_CHANGE : hand.blockedReason();
            finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL,
                    WireExecCodes.BLOCKED, step.pos(), reason);
            return;
        }
        InstructionId id = c.newInstructionId();
        if (id == null) return;
        Instruction instruction = new Instruction(id, c.taskId(), "automation.place",
                step.instructionArgs(), InstructionPolicy.world(PLACE_TIMEOUT_TICKS, true));
        boolean accepted;
        try {
            accepted = c.requestInstruction(instruction);
        } catch (RuntimeException unavailable) {
            accepted = false;
        }
        if (!accepted) return;
        activeId = id;
        activeIndex = nextIndex;
        phase = WireExecPhase.PLACING;
    }

    private WirePlacementStep nextPlacement() {
        while (nextIndex < plan.steps().size()) {
            WirePlacementStep candidate = plan.steps().get(nextIndex);
            if (candidate.reused() || candidate.alreadyMatched()) {
                nextIndex++;
                continue;
            }
            return candidate;
        }
        return null;
    }

    public void onInstructionResult(TaskContext c, InstructionResult result) {
        if (terminal || receipt != null || result == null || activeId == null
                || !activeId.equals(result.instructionId())) return;
        lastTick = c.tick();
        WirePlacementStep step = plan.steps().get(activeIndex);
        InstructionStatus status = result.status();
        if (status == InstructionStatus.COMPLETED) {
            WireWorldView after = readView(center());
            if (!cellConfirmed(after, step)) {
                activeId = null;
                finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.UNCERTAIN,
                        WireExecCodes.NO_ROUTE, step.pos(), "completed-not-confirmed-by-readback");
                return;
            }
            confirmStep(step);
            return;
        }
        if (status == InstructionStatus.FAILED) {
            WireWorldView after = readView(center());
            if (cellConfirmed(after, step)) {
                activeId = null;
                finish(c, WireExecOutcome.UNCERTAIN, WireExecCodes.NO_ROUTE, step.pos(),
                        "failed-result-contradicts-readback");
                return;
            }
            activeId = null;
            lastInstructionFailureTick = c.tick();
            if (retriesUsed < BuildDriver.MAX_STEP_RETRIES) {
                retriesUsed++;
                retryNotBefore = c.tick() + BuildDriver.STEP_RETRY_BACKOFF_TICKS;
                phase = WireExecPhase.HAND;
            } else {
                finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL,
                        WireExecCodes.RETRIES_EXHAUSTED, step.pos(), "retries-exhausted:" + result.code());
            }
            return;
        }
        if (status == InstructionStatus.PARTIAL) {
            WireWorldView after = readView(center());
            activeId = null;
            if (cellConfirmed(after, step)) confirmStepValue(step);
            finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL,
                    result.code() != null && !result.code().isBlank() ? result.code() : WireExecCodes.NO_ROUTE,
                    step.pos(), "instruction-partial");
            return;
        }
        if (status == InstructionStatus.UNCERTAIN) {
            activeId = null;
            finish(c, WireExecOutcome.UNCERTAIN, result.code() != null && !result.code().isBlank()
                    ? result.code() : WireExecCodes.NO_ROUTE, step.pos(), "instruction-uncertain-no-replay");
            return;
        }
        if (status == InstructionStatus.CANCELLED) {
            activeId = null;
            finishCancelled(c);
            return;
        }
        // RUN/INTENT/FUTURE statuses leave the single active instruction in-flight.
    }

    private void confirmStep(WirePlacementStep step) {
        confirmStepValue(step);
        activeId = null;
        retriesUsed = 0;
        retryNotBefore = 0L;
        nextIndex = activeIndex + 1;
        activeIndex = -1;
        phase = WireExecPhase.HAND;
    }
    private void confirmStepValue(WirePlacementStep step) {
        placed.add(step.pos());
        used.merge(step.itemToken(), 1, Integer::sum);
    }

    private boolean cellConfirmed(WireWorldView view, WirePlacementStep step) {
        if (view.snapshot() == null || !view.loaded(step.pos())) return false;
        Optional<WireObservedCell> found = view.wireAt(step.pos());
        if (found.isEmpty()) return false;
        WireObservedCell cell = found.get();
        WireTypeSpec type = catalog.find(request.spec().family(), request.spec().cableId()).orElse(null);
        if (type == null || !cell.loaded() || !step.piece().equals(cell.blockId())
                || !request.spec().cableId().equals(cell.cableId())) return false;
        if (cell.meta() != expectedMeta(type, step.piece())) return false;
        return (cell.connectionMask() & step.expectedMask()) == step.expectedMask()
                && Integer.bitCount(cell.connectionMask()) <= type.maxConnections();
    }
    private static int expectedMeta(WireTypeSpec type, String piece) {
        for (WirePiece p : new WirePiece[]{type.cornerPiece().orElse(null), type.junctionPiece().orElse(null),
                type.endpointPiece().orElse(null)}) {
            if (p != null && p.blockId().equals(piece)) return p.meta();
        }
        return type.meta();
    }

    private void verifyAndFinish(TaskContext c) {
        phase = WireExecPhase.VERIFYING;
        WireWorldView observed = readView(center());
        WireReadbackResult checked = WireReadbackVerifier.verify(request.spec(), route, catalog, observed);
        if (!checked.ok()) {
            phase = WireExecPhase.LOAD_CHECK;
            verified.clear();
            finish(c, placed.isEmpty() ? WireExecOutcome.FAILED : WireExecOutcome.PARTIAL,
                    WireExecCodes.isKnown(checked.primaryCode()) ? checked.primaryCode() : WireExecCodes.NO_ROUTE,
                    checked.failureAt(), checked.detail());
            return;
        }
        verified.addAll(new LinkedHashSet<>(route.path()));
        WireLoadVerification loads = loadVerifier.verify(request.spec(), route, observed, checked);
        loadStates = loads.states();
        loadVerified = loads.loadVerified();
        phase = WireExecPhase.LOAD_CHECK;
        boolean anyUnverified = loadStates.values().stream().anyMatch(s -> s == LoadState.UNVERIFIED);
        if (anyUnverified) {
            finish(c, WireExecOutcome.COMPLETED, null, null, null, WireExecEvidence.of(
                    "diagnosticCode", WireExecCodes.LOAD_UNVERIFIED, "messageKey", WireExecMessages.LOAD_UNVERIFIED,
                    "loadBasis", loads.evidence()));
        } else {
            finish(c, WireExecOutcome.COMPLETED, null, null, null, WireExecEvidence.of(
                    "messageKey", WireExecMessages.LOAD_VERIFIED, "loadBasis", loads.evidence()));
        }
    }

    private WireExecReceipt finish(TaskContext c, WireExecOutcome outcome, String code, GridPos failureAt,
            String detail) {
        return finish(c, outcome, code, failureAt, detail, WireExecEvidence.empty());
    }
    private WireExecReceipt finish(TaskContext c, WireExecOutcome outcome, String code, GridPos failureAt,
            String detail, WireExecEvidence extra) {
        if (terminal && receipt != null) return receipt;
        terminal = true;
        phase = outcome == WireExecOutcome.CANCELLED ? WireExecPhase.STOPPED : WireExecPhase.DONE;
        if (outcome == WireExecOutcome.FAILED) phase = WireExecPhase.STOPPED;
        if (outcome == WireExecOutcome.PARTIAL || outcome == WireExecOutcome.UNCERTAIN) phase = WireExecPhase.STOPPED;
        // Unused prepared materials are only returned through the explicit material port receipt path.
        LinkedHashMap<ItemKey, Integer> remaining = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : withdrawn.entrySet()) {
            int left = entry.getValue() - used.getOrDefault(entry.getKey(), 0);
            if (left > 0) remaining.put(entry.getKey(), left);
        }
        if (!remaining.isEmpty()) {
            WireMaterialPort.LeftoverResult returned;
            try {
                returned = materials.returnLeftover(request, Collections.unmodifiableMap(remaining));
            } catch (RuntimeException unavailable) {
                returned = null;
            }
            int declared = remaining.values().stream().mapToInt(Integer::intValue).sum();
            if (returned != null && returned.confirmed() && returned.returned() >= declared) remaining.clear();
            extra = extra.with("leftoverDeclared", declared);
        }
        leftover = Collections.unmodifiableMap(new LinkedHashMap<>(remaining));
        WireExecEvidence ev = new WireExecEvidence(new LinkedHashMap<>(extra.values()));
        ev = ev.with("outcome", outcome.name(), "phase", phase.name(), "routeCells", route == null ? 0 : route.path().size(),
                "placedCount", placed.size(), "verifiedCount", verified.size(), "retriesUsed", retriesUsed,
                "loadVerified", loadVerified);
        if (code != null) ev = ev.with("failureCode", code, "messageKey", WireExecMessages.keyFor(code));
        boolean allVerified = !loadStates.isEmpty() && loadStates.values().stream().allMatch(s -> s == LoadState.VERIFIED);
        if (outcome == WireExecOutcome.COMPLETED && !allVerified) {
            ev = ev.with("diagnosticCode", WireExecCodes.LOAD_UNVERIFIED, "messageKey",
                    WireExecMessages.LOAD_UNVERIFIED);
        }
        long revision = query.revision();
        receipt = new WireExecReceipt(request.spec().wiringId(), taskId, request.spec().dimension(), routeHash,
                List.copyOf(placed), plan == null ? List.of() : plan.reusedCells(),
                plan == null ? List.of() : plan.alreadyMatchedCells(), List.copyOf(verified),
                loadStates, Collections.unmodifiableMap(new LinkedHashMap<>(used)), leftover,
                code, failureAt, detail == null ? "" : detail, loadVerified, ev, lastTick, Math.max(0L, revision));
        completeTask(c, outcome, code, detail);
        return receipt;
    }

    private void completeTask(TaskContext c, WireExecOutcome outcome, String code, String detail) {
        if (c == null) return;
        try {
            if (outcome == WireExecOutcome.COMPLETED) {
                c.complete();
            } else if (outcome == WireExecOutcome.FAILED || outcome == WireExecOutcome.PARTIAL
                    || outcome == WireExecOutcome.UNCERTAIN) {
                String taskCode = code != null && code.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}")
                        ? code : WireExecCodes.BLOCKED;
                LinkedHashMap<String, String> args = new LinkedHashMap<>();
                args.put("outcome", outcome.name());
                args.put("detail", detail == null ? "" : detail);
                args.put("needsAttention", Boolean.toString(outcome == WireExecOutcome.UNCERTAIN));
                c.fail(new TaskFailure(taskCode, WireExecMessages.keyFor(code), args, false));
            }
        } catch (RuntimeException ignored) {
            // Receipt remains authoritative even if the host task state has already moved.
        }
    }

    private void finishCancelled(TaskContext c) {
        terminal = true;
        phase = WireExecPhase.STOPPED;
        cancelled = true;
        finish(c, WireExecOutcome.CANCELLED, null, null, "cancelled");
    }

    public void onPause() { if (!terminal) paused = true; }
    public void onResume() { if (!terminal) { paused = false; retryNotBefore = 0L; } }
    public void onCancel(TaskContext c) {
        if (terminal || receipt != null) return;
        cancelled = true;
        lastTick = c == null ? lastTick : c.tick();
        finish(c, WireExecOutcome.CANCELLED, null, null, "cancelled");
    }

    /** Read-only recovery: never touches materials, protection, instructions or world. */
    public WireExecReceipt reconcile(TaskContext c, RecoveryReport report) {
        lastTick = c == null ? 0L : c.tick();
        taskId = c == null ? taskId : c.taskId();
        if (receipt != null) return receipt;
        if (request == null) {
            terminal = true;
            return null;
        }
        WireWorldView observed = readView(center());
        WiringSpec recoverySpec = new WiringSpec(request.spec().wiringId(), request.spec().dimension(),
                request.spec().family(), request.spec().cableId(), request.spec().endpoints(),
                request.spec().constraints(), request.spec().junctionAllowed(), true);
        WireResult routed;
        try {
            routed = route(recoverySpec, observed, CancelToken.none());
        } catch (RuntimeException unavailable) {
            routed = null;
        }
        terminal = true;
        phase = WireExecPhase.STOPPED;
        if (routed == null || routed.route().isEmpty()) {
            WireExecOutcome outcome = WireExecOutcome.UNCERTAIN;
            String code = routed == null ? WireExecCodes.NO_ROUTE : routed.failureCode();
            return recoveredReceipt(outcome, code, routed == null ? null : routed.failureAt(),
                    "recover-reroute-unavailable", List.of(), Map.of());
        }
        WireRoute recoveredRoute = routed.route().get();
        routeHash = "wire-" + Integer.toHexString((recoverySpec.wiringId() + "|" + recoverySpec.cableId()
                + "|" + recoveredRoute.path() + "|" + recoveredRoute.materialCost()).hashCode());
        WireReadbackResult checked = WireReadbackVerifier.verify(request.spec(), recoveredRoute, catalog, observed);
        if (checked.ok()) {
            WireLoadVerification loads = loadVerifier.verify(request.spec(), recoveredRoute, observed, checked);
            loadStates = loads.states();
            loadVerified = loads.loadVerified();
            return recoveredReceipt(WireExecOutcome.COMPLETED, null, null, "recover-read-only",
                    new ArrayList<>(new LinkedHashSet<>(recoveredRoute.path())), loadStates);
        }
        boolean anyWire = recoveredRoute.path().stream().anyMatch(p -> observed.wireAt(p).isPresent());
        WireExecOutcome outcome = anyWire ? WireExecOutcome.PARTIAL : WireExecOutcome.UNCERTAIN;
        return recoveredReceipt(outcome, checked.primaryCode(), checked.failureAt(), "recover-readback:" + checked.detail(),
                List.of(), Map.of());
    }

    private WireExecReceipt recoveredReceipt(WireExecOutcome outcome, String code, GridPos at, String detail,
            List<GridPos> verifiedCells, Map<GridPos, LoadState> states) {
        WireExecEvidence ev = WireExecEvidence.of("outcome", outcome.name(), "recovery", "read_only",
                "verifiedCount", verifiedCells.size());
        if (code != null) ev = ev.with("failureCode", code, "messageKey", WireExecMessages.keyFor(code));
        if (outcome == WireExecOutcome.COMPLETED && !loadVerified) {
            ev = ev.with("diagnosticCode", WireExecCodes.LOAD_UNVERIFIED, "messageKey",
                    WireExecMessages.LOAD_UNVERIFIED);
        }
        receipt = new WireExecReceipt(request.spec().wiringId(), taskId == null ? new TaskId(new java.util.UUID(0, 0)) : taskId,
                request.spec().dimension(), routeHash, List.of(), List.of(), List.of(), verifiedCells, states,
                Map.of(), Map.of(), code, at, detail, loadVerified, ev, lastTick, Math.max(0L, query.revision()));
        return receipt;
    }
}
