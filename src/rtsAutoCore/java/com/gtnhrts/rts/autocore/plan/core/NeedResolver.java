package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanEdge;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionDecision;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionKind;
import com.gtnhrts.rts.autocore.recipe.direction.ProductProtection;
import com.gtnhrts.rts.autocore.recipe.direction.RouteOption;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejection;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Recursive target decomposition with cycle guard, rollback and factual failure evidence. */
final class NeedResolver {

    private final PlanRequest request;
    private final AllocationLedger ledger;
    private final BatchPlanner batchPlanner;
    private final StagePass stagePass;
    private final StationSelector stationSelector;
    private final SearchGuard guard;
    private final RouteExpander expander;
    private final List<FailureEvidence> failures = new ArrayList<>();
    private final List<PlanDiagnostic> diagnostics = new ArrayList<>();
    private final Deque<ResourceKey> activeKeys = new ArrayDeque<>();
    private final LinkedHashSet<ResourceKey> reservedTools = new LinkedHashSet<>();
    private long nodesVisited;

    NeedResolver(PlanRequest request, AllocationLedger ledger, BatchPlanner batchPlanner,
            StagePass stagePass, RouteOrder routeOrder, StationSelector stationSelector,
            SearchGuard guard) {
        this.request = Objects.requireNonNull(request, "request");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.batchPlanner = Objects.requireNonNull(batchPlanner, "batchPlanner");
        this.stagePass = Objects.requireNonNull(stagePass, "stagePass");
        this.stationSelector = Objects.requireNonNull(stationSelector, "stationSelector");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.expander = new RouteExpander(
                new RouteExpander.PlanRequestView(request.catalog(), request.policy()), routeOrder);
    }

    long nodesVisited() {
        return nodesVisited;
    }

    List<FailureEvidence> failures() {
        return Collections.unmodifiableList(new ArrayList<>(failures));
    }

    List<PlanDiagnostic> diagnostics() {
        return PlanCoreDiagnostics.distinctSorted(diagnostics);
    }

    boolean ensure(ResourceKey key, int need, int depth) {
        Objects.requireNonNull(key, "key");
        if (need <= 0) {
            return true;
        }
        nodesVisited++;
        guard.beginNode(depth, key.canonical());
        if (guard.stopped()) {
            return false;
        }
        if (activeKeys.contains(key)) {
            failures.add(new FailureEvidence(key, need, ledger.availableRaw(key), depth,
                    ledger.stageCount(), List.of(RouteRejectionReason.SELF_LOOP),
                    List.of(), List.of(), false, 1, List.of("cycle", "sum:cycle:" + key.canonical()),
                    RouteFailureCause.CYCLE, List.of(), List.of(), List.of(),
                    SearchTerminationEvidence.untyped()));
            return false;
        }
        RouteExpander.Expanded expanded = expander.expand(key, need, ledger, reservedTools,
                ledger.stageCount());
        diagnostics.addAll(expanded.decision().diagnostics());
        List<RouteOption> routes = new ArrayList<>(expanded.ordered());
        List<RouteRejectionReason> routeReasons = rejectionReasons(expanded.decision());
        List<AltAttempt> attempts = new ArrayList<>();
        List<StationReject> stationRejects = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        List<SlotAllocationEvidence> nodeSlotEvidence = new ArrayList<>();
        List<PortConstraintEvidence> nodePortEvidence = new ArrayList<>();
        List<RouteTrace> traces = new ArrayList<>();
        for (RouteOption option : routes) {
            traces.add(new RouteTrace(option));
        }
        if (routes.isEmpty()) {
            List<CandidateRouteEvidence> typedRejected = rejectedRoutes(expanded.decision().rejected(), 0);
            RouteFailureCause cause = aggregateCause(typedRejected.stream().map(CandidateRouteEvidence::cause).toList());
            if (cause == RouteFailureCause.LEGACY_UNSPECIFIED || cause == RouteFailureCause.NONE) {
                cause = routeReasons.isEmpty() ? RouteFailureCause.ROUTE_REJECTED : causeOfRejection(routeReasons.get(0));
            }
            failures.add(new FailureEvidence(key, need, ledger.availableRaw(key), depth,
                    ledger.stageCount(), routeReasons, List.of(), List.of(), false, 1,
                    List.of("no_eligible_route", "sum:no_route"), cause, typedRejected, List.of(), List.of(),
                    SearchTerminationEvidence.untyped()));
            return false;
        }
        guard.checkCandidates(routes.size());
        if (guard.stopped()) {
            return false;
        }
        activeKeys.addLast(key);
        try {
            int routeOrdinal = -1;
            for (RouteOption option : routes) {
                routeOrdinal++;
                RouteTrace trace = traces.get(routeOrdinal);
                if (guard.stopped()) {
                    markStopped(trace, guard);
                    break;
                }
                Recipe recipe = option.recipe();
                AllocationLedger.Snapshot routeSnapshot = ledger.snapshot();
                LinkedHashSet<ResourceKey> reservedSnapshot = new LinkedHashSet<>(reservedTools);
                steps.add("route:" + recipe.id().canonical());
                Set<ResourceKey> ownTools = toolKeys(recipe);
                if (ProductProtection.isConsumed(recipe, ownTools)) {
                    attempts.add(new AltAttempt(key, need, false, "reserved_tool_protected"));
                    trace.fail(RouteAttemptOutcome.DISABLED, RouteFailureCause.RESERVED_TOOL_PROTECTED, "", null);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                reservedTools.addAll(ownTools);
                int routeStageIndex = ledger.stageCount();
                guard.checkStages(routeStageIndex + 1);
                if (guard.stopped()) {
                    markStopped(trace, guard);
                    restore(routeSnapshot, reservedSnapshot);
                    break;
                }
                int stationRejectMark = stationRejects.size();
                List<Station> eligibleStations = new ArrayList<>();
                for (Station station : request.stations()) {
                    StationEligibility.Assessment assessment = StationEligibility.assess(station,
                            recipe, request.policy());
                    if (assessment.eligible()) {
                        eligibleStations.add(station);
                    } else {
                        stationRejects.addAll(assessment.rejects());
                    }
                }
                if (eligibleStations.isEmpty()) {
                    attempts.add(new AltAttempt(key, need, false, "no_eligible_station"));
                    steps.add("station:none");
                    trace.fail(RouteAttemptOutcome.NO_STATION, RouteFailureCause.NO_ELIGIBLE_STATION,
                            stationCode(stationRejects.subList(stationRejectMark, stationRejects.size())), null);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                Optional<Station> selectedOptional;
                try {
                    selectedOptional = stationSelector.select(eligibleStations, recipe,
                            request.policy());
                } catch (RuntimeException failure) {
                    selectedOptional = null;
                }
                if (selectedOptional == null || selectedOptional.isEmpty()
                        || !eligibleStations.contains(selectedOptional.get())) {
                    attempts.add(new AltAttempt(key, need, false, "station_selector_invalid"));
                    trace.fail(RouteAttemptOutcome.INTERNAL_ERROR, RouteFailureCause.STATION_SELECTOR_INVALID,
                            "", null);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                Station selected = selectedOptional.get();
                StationEligibility.Assessment selectedAssessment = StationEligibility.assess(
                        selected, recipe, request.policy());
                Optional<StationId> preferred = Optional.of(selected.id());
                int remainingStageBudget = request.budget().maxStages() - routeStageIndex;
                BatchRequest batchRequest = new BatchRequest(recipe, key, need, routeStageIndex,
                        preferred, eligibleStations, request.topology(), request.policy(),
                        Math.max(0, remainingStageBudget));
                BatchDecision batchDecision;
                try {
                    batchDecision = batchPlanner.decide(batchRequest);
                } catch (RuntimeException failure) {
                    batchDecision = null;
                }
                if (batchDecision == null) {
                    attempts.add(new AltAttempt(key, need, false, "batch_hook_null"));
                    trace.fail(RouteAttemptOutcome.INTERNAL_ERROR, RouteFailureCause.BATCH_HOOK_INVALID, "", null);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                diagnostics.addAll(batchDecision.diagnostics());
                addPortEvidence(nodePortEvidence, batchDecision.diagnostics(), batchDecision.requiredPorts(),
                        batchDecision.chains(), batchDecision.feasible());
                if (!batchDecision.feasible() || batchDecision.batches() <= 0
                        || batchDecision.yieldPerBatch() <= 0 || !batchDecision.slotFit()
                        || (long) batchDecision.batches() * batchDecision.yieldPerBatch() < need) {
                    String reason = batchDecision.feasible() ? "batch_yield_insufficient"
                            : batchDecision.rejectReason();
                    attempts.add(new AltAttempt(key, need, false, reason));
                    classifyBatchFailure(trace, batchDecision);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                int quantum = CoreBatchPlanner.effectiveQuantum(recipe);
                int failuresBefore = failures.size();
                SlotAllocator.Result allocation = SlotAllocator.allocate(ledger, recipe,
                        batchDecision.batches(), quantum,
                        (shortageKey, amount) -> ensure(shortageKey, amount, depth + 1));
                nodeSlotEvidence.addAll(allocation.slotEvidence());
                attempts.addAll(allocation.attempts());
                if (guard.stopped()) {
                    markStopped(trace, guard);
                    restore(routeSnapshot, reservedSnapshot);
                    break;
                }
                if (!allocation.success()) {
                    RouteFailureCause nested = nestedCause(failures, failuresBefore);
                    RouteAttemptOutcome outcome;
                    RouteFailureCause cause;
                    String code;
                    boolean typedQuantumBlocked = allocation.slotEvidence().stream()
                            .anyMatch(SlotAllocationEvidence::quantumBlocked);
                    if (typedQuantumBlocked) {
                        outcome = RouteAttemptOutcome.QUANTUM;
                        cause = RouteFailureCause.QUANTUM_BLOCKED;
                        code = PlanCoreDiagnostics.BATCH_QUANTUM;
                    } else if (nested == RouteFailureCause.CYCLE) {
                        outcome = RouteAttemptOutcome.CYCLE;
                        cause = RouteFailureCause.CYCLE;
                        code = "";
                    } else if (nested == RouteFailureCause.QUANTUM_BLOCKED) {
                        outcome = RouteAttemptOutcome.QUANTUM;
                        cause = RouteFailureCause.QUANTUM_BLOCKED;
                        code = PlanCoreDiagnostics.BATCH_QUANTUM;
                    } else if (nested == RouteFailureCause.SHARED_PORT_CONFLICT) {
                        outcome = RouteAttemptOutcome.SHARED_PORT_CONFLICT;
                        cause = RouteFailureCause.SHARED_PORT_CONFLICT;
                        code = PlanCoreDiagnostics.SHARED_PORT;
                    } else if (nested != null && nested != RouteFailureCause.LEGACY_UNSPECIFIED
                            && nested != RouteFailureCause.NONE) {
                        outcome = RouteAttemptOutcome.UPSTREAM_FAILURE;
                        cause = nested;
                        code = "";
                    } else {
                        outcome = RouteAttemptOutcome.MISSING;
                        cause = RouteFailureCause.MISSING_RESOURCE;
                        code = "RTS-PLAN-007";
                    }
                    trace.fail(outcome, cause, code, allocation.missingResource());
                    failures.add(new FailureEvidence(allocation.missingResource(),
                            allocation.required(), allocation.available(), depth + 1,
                            ledger.stageCount(), List.of(), allocation.attempts(),
                            new ArrayList<>(stationRejects), allocation.quantumBlocked(), allocation.quantum(),
                            allocation.steps(), cause,
                            typedRoutes(traces, routeOrdinal, expanded.decision().rejected()),
                            new ArrayList<>(nodeSlotEvidence), new ArrayList<>(nodePortEvidence),
                            SearchTerminationEvidence.untyped()));
                    attempts.add(new AltAttempt(key, need, false, "slot_allocation_failed"));
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                guard.checkStages(ledger.stageCount() + 1);
                if (guard.stopped()) {
                    markStopped(trace, guard);
                    restore(routeSnapshot, reservedSnapshot);
                    break;
                }
                int stageIndex = ledger.stageCount();
                Map<ResourceKey, Integer> committed = ledger.committedWith(allocation.holds());
                StagePassRequest stageRequest = new StagePassRequest(stageIndex, recipe,
                        batchDecision.batches(), quantum, allocation.consumed(), List.of(),
                        Optional.of(selected), request.topology(), request.confirmedStock(),
                        committed, request.policy());
                StagePassResult stageResult;
                try {
                    stageResult = stagePass.apply(stageRequest);
                } catch (RuntimeException failure) {
                    stageResult = null;
                }
                if (stageResult == null) {
                    attempts.add(new AltAttempt(key, need, false, "stage_hook_null"));
                    trace.fail(RouteAttemptOutcome.INTERNAL_ERROR, RouteFailureCause.STAGE_HOOK_INVALID, "", null);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                diagnostics.addAll(stageResult.diagnostics());
                addPortEvidence(nodePortEvidence, stageResult.diagnostics(), stageResult.requiredPorts(),
                        stageResult.chains(), stageResult.feasible());
                if (!stageResult.feasible()) {
                    ResourceKey missing = missingStageResource(recipe, committed,
                            batchDecision.batches());
                    attempts.add(new AltAttempt(key, need, false, stageResult.rejectReason()));
                    String code = stageResult.code() == null ? "" : stageResult.code();
                    if (PlanCoreDiagnostics.SHARED_PORT.equals(code) || hasCode(stageResult.diagnostics(),
                            PlanCoreDiagnostics.SHARED_PORT)) {
                        trace.fail(RouteAttemptOutcome.SHARED_PORT_CONFLICT, RouteFailureCause.SHARED_PORT_CONFLICT,
                                PlanCoreDiagnostics.SHARED_PORT, missing);
                    } else if ("RTS-PLAN-008".equals(code) || "RTS-PLAN-009".equals(code)) {
                        trace.fail(RouteAttemptOutcome.MISSING, RouteFailureCause.STAGE_INPUT_MISSING, code, missing);
                    } else {
                        trace.fail(RouteAttemptOutcome.STAGE_REJECTED, RouteFailureCause.STAGE_REJECTED, code, missing);
                    }
                    if (missing != null) {
                        RouteFailureCause cause = trace.cause == RouteFailureCause.STAGE_REJECTED
                                ? RouteFailureCause.STAGE_REJECTED : trace.cause;
                        failures.add(new FailureEvidence(missing, need,
                                Math.max(0, ledger.availableRaw(missing)), depth + 1,
                                ledger.stageCount(), List.of(), List.of(), new ArrayList<>(stationRejects), false,
                                quantum, List.of("stage:" + stageResult.rejectReason()), cause,
                                typedRoutes(traces, routeOrdinal, expanded.decision().rejected()),
                                new ArrayList<>(nodeSlotEvidence), new ArrayList<>(nodePortEvidence),
                                SearchTerminationEvidence.untyped()));
                    }
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                if (!stageResult.consumed().equals(allocation.consumed())
                        || !stageResult.extraStages().isEmpty()) {
                    attempts.add(new AltAttempt(key, need, false, "stage_hook_unsupported"));
                    trace.fail(RouteAttemptOutcome.STAGE_REJECTED, RouteFailureCause.STAGE_HOOK_UNSUPPORTED, "", null);
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
                flags.addAll(stageResult.flags());
                flags.addAll(batchDecision.flags());
                flags.addAll(selectedAssessment.flags());
                if (option.kind() == DirectionKind.RECYCLE) {
                    flags.add(StageFlag.RECYCLE);
                }
                if (option.probabilistic()) {
                    flags.add(StageFlag.PROBABILISTIC);
                }
                if (!batchDecision.chains().isEmpty()) {
                    flags.add(StageFlag.SHARED_PORT);
                }
                Set<PortId> requiredPorts = new TreeSet<>(Comparator.comparing(PortId::value));
                requiredPorts.addAll(batchDecision.requiredPorts());
                requiredPorts.addAll(stageResult.requiredPorts());
                List<ItemKey> tools = new ArrayList<>(stageResult.tools());
                tools.sort(Comparator.comparing(ItemKey::canonical));
                String stageId = "s" + stageIndex + ":" + recipe.id().canonical() + ":"
                        + key.canonical();
                PlanStage stage = new PlanStage(stageIndex, stageId, recipe.id(),
                        batchDecision.batches(), stageResult.consumed(),
                        stageResult.guaranteedOutputs(), stageResult.chancedOutputs(), tools,
                        stageResult.toolUses(), Optional.of(selected.id()),
                        Collections.unmodifiableSet(requiredPorts),
                        Collections.unmodifiableSet(flags));
                ledger.recordProducedEdges(stageIndex, allocation.holds());
                for (BatchChain chain : batchDecision.chains()) {
                    ledger.addEdge(EdgeBuilder.chain(stageIndex, stageIndex, key,
                            Math.max(1, batchDecision.batches()), chain));
                }
                ledger.appendStage(stage, stageResult.guaranteedOutputs());
                trace.succeed();
                attempts.add(new AltAttempt(key, need, true, "produced"));
                return true;
            }
            for (RouteTrace trace : traces) {
                if (trace.outcome == null) markStopped(trace, guard);
            }
            List<CandidateRouteEvidence> typed = typedRoutes(traces, traces.size() - 1,
                    expanded.decision().rejected());
            RouteFailureCause rootCause = aggregateCause(typed.stream().map(CandidateRouteEvidence::cause).toList());
            failures.add(new FailureEvidence(key, need, ledger.availableRaw(key), depth,
                    ledger.stageCount(), routeReasons, attempts, new ArrayList<>(stationRejects), false, 1,
                    steps, rootCause, typed, new ArrayList<>(nodeSlotEvidence), new ArrayList<>(nodePortEvidence),
                    SearchTerminationEvidence.untyped()));
            return false;
        } finally {
            activeKeys.removeLast();
        }
    }

    private static final class RouteTrace {
        final RouteOption option;
        RouteAttemptOutcome outcome;
        RouteFailureCause cause;
        String code = "";
        ResourceKey missing;
        RouteTrace(RouteOption option) { this.option = Objects.requireNonNull(option, "option"); }
        void fail(RouteAttemptOutcome o, RouteFailureCause c, String code, ResourceKey missing) {
            this.outcome = Objects.requireNonNull(o, "outcome");
            this.cause = Objects.requireNonNull(c, "cause");
            this.code = code == null ? "" : code;
            this.missing = missing;
        }
        void succeed() { outcome = RouteAttemptOutcome.OK; cause = RouteFailureCause.NONE; code = ""; missing = null; }
    }

    private static void markStopped(RouteTrace trace, SearchGuard guard) {
        SearchOutcome stopped = guard.stopped() ? guard.outcome() : null;
        if (stopped == SearchOutcome.CANCELLED) {
            trace.fail(RouteAttemptOutcome.CANCELLED, RouteFailureCause.CANCELLED, PlanCoreDiagnostics.CANCELLED, null);
        } else if (stopped == SearchOutcome.TRUNCATED) {
            trace.fail(RouteAttemptOutcome.TRUNCATED, RouteFailureCause.TRUNCATED,
                    PlanCoreDiagnostics.BUDGET_EXHAUSTED, null);
        } else if (stopped == SearchOutcome.BUDGET) {
            trace.fail(RouteAttemptOutcome.BUDGET_EXHAUSTED, RouteFailureCause.BUDGET_EXHAUSTED,
                    PlanCoreDiagnostics.BUDGET_EXHAUSTED, null);
        } else {
            trace.fail(RouteAttemptOutcome.INTERNAL_ERROR, RouteFailureCause.INTERNAL_ERROR, "", null);
        }
    }

    private static List<CandidateRouteEvidence> typedRoutes(List<RouteTrace> traces, int upToInclusive,
            List<RouteRejection> rejected) {
        List<CandidateRouteEvidence> out = new ArrayList<>();
        int limit = Math.min(upToInclusive, traces.size() - 1);
        for (int i = 0; i <= limit; i++) {
            RouteTrace trace = traces.get(i);
            RouteOption o = trace.option;
            out.add(new CandidateRouteEvidence(i, o.recipe().id(), o.kind(), o.pinned(), o.probabilistic(),
                    trace.outcome, trace.cause, trace.code, trace.missing, null));
        }
        out.addAll(rejectedRoutes(rejected, out.size()));
        return out;
    }

    private static List<CandidateRouteEvidence> rejectedRoutes(List<RouteRejection> rejected, int startOrder) {
        List<CandidateRouteEvidence> out = new ArrayList<>();
        int order = startOrder;
        for (RouteRejection rejection : rejected) {
            RouteRejectionReason reason = rejection.reason();
            RouteAttemptOutcome outcome = reason == RouteRejectionReason.SELF_LOOP
                    ? RouteAttemptOutcome.CYCLE : RouteAttemptOutcome.DISABLED;
            out.add(new CandidateRouteEvidence(order++, rejection.recipeId(), null, false, false, outcome,
                    causeOfRejection(reason), "", null, reason));
        }
        return out;
    }

    private static RouteFailureCause causeOfRejection(RouteRejectionReason reason) {
        return switch (reason) {
            case SELF_LOOP -> RouteFailureCause.CYCLE;
            case RESERVED_TOOL_PROTECTED -> RouteFailureCause.RESERVED_TOOL_PROTECTED;
            case TARGET_PROTECTED -> RouteFailureCause.TARGET_PROTECTED;
            case CHANCED_TARGET_DISALLOWED -> RouteFailureCause.CHANCED_TARGET_DISALLOWED;
            case PIN_DISABLED, PIN_INFEASIBLE -> RouteFailureCause.PIN_RESTRICTED;
            case RECYCLE_DISABLED, RECYCLE_NOT_PINNED -> RouteFailureCause.RECYCLE_RESTRICTED;
            case PASSIVE_LINE, MANUAL_ONLY -> RouteFailureCause.NON_EXECUTABLE_ROUTE;
            case INVALID_RECIPE, NOT_PRODUCER -> RouteFailureCause.ROUTE_INVALID;
        };
    }

    private static RouteFailureCause aggregateCause(List<RouteFailureCause> causes) {
        List<RouteFailureCause> priority = List.of(RouteFailureCause.CYCLE, RouteFailureCause.QUANTUM_BLOCKED,
                RouteFailureCause.SHARED_PORT_CONFLICT, RouteFailureCause.MISSING_RESOURCE,
                RouteFailureCause.STAGE_INPUT_MISSING, RouteFailureCause.UPSTREAM_FAILURE,
                RouteFailureCause.RESERVED_TOOL_PROTECTED, RouteFailureCause.NO_ELIGIBLE_STATION,
                RouteFailureCause.BATCH_LIMIT, RouteFailureCause.BATCH_REJECTED,
                RouteFailureCause.BATCH_YIELD_INSUFFICIENT, RouteFailureCause.STAGE_REJECTED,
                RouteFailureCause.RESERVED_TOOL_PROTECTED, RouteFailureCause.RESERVED_TOOL_PROTECTED,
                RouteFailureCause.PIN_RESTRICTED, RouteFailureCause.RECYCLE_RESTRICTED,
                RouteFailureCause.NON_EXECUTABLE_ROUTE, RouteFailureCause.TARGET_PROTECTED,
                RouteFailureCause.CHANCED_TARGET_DISALLOWED, RouteFailureCause.ROUTE_INVALID,
                RouteFailureCause.BUDGET_EXHAUSTED, RouteFailureCause.CANCELLED,
                RouteFailureCause.TRUNCATED, RouteFailureCause.INTERNAL_ERROR);
        for (RouteFailureCause candidate : priority) if (causes.contains(candidate)) return candidate;
        return RouteFailureCause.ROUTE_REJECTED;
    }

    private static void classifyBatchFailure(RouteTrace trace, BatchDecision decision) {
        String code = decision.code() == null ? "" : decision.code();
        if (PlanCoreDiagnostics.SHARED_PORT.equals(code)
                || hasCode(decision.diagnostics(), PlanCoreDiagnostics.SHARED_PORT)) {
            trace.fail(RouteAttemptOutcome.SHARED_PORT_CONFLICT, RouteFailureCause.SHARED_PORT_CONFLICT,
                    PlanCoreDiagnostics.SHARED_PORT, null);
        } else if (!decision.feasible()) {
            boolean limit = PlanCoreDiagnostics.BUDGET_EXHAUSTED.equals(code)
                    || "budget_exhausted".equals(decision.rejectReason())
                    || "batch_overflow".equals(decision.rejectReason());
            trace.fail(RouteAttemptOutcome.BATCH_REJECTED,
                    limit ? RouteFailureCause.BATCH_LIMIT : RouteFailureCause.BATCH_REJECTED, code, null);
        } else {
            trace.fail(RouteAttemptOutcome.BATCH_REJECTED, RouteFailureCause.BATCH_YIELD_INSUFFICIENT, code, null);
        }
    }

    private static RouteFailureCause nestedCause(List<FailureEvidence> failures, int from) {
        List<RouteFailureCause> causes = new ArrayList<>();
        for (int i = from; i < failures.size(); i++) causes.add(failures.get(i).rootCause());
        RouteFailureCause cause = aggregateCause(causes);
        return cause == RouteFailureCause.ROUTE_REJECTED ? null : cause;
    }

    private static String stationCode(List<StationReject> rejects) {
        if (rejects == null || rejects.isEmpty()) return "";
        for (StationReject reject : rejects) {
            if (!Set.of("machine_group", "recipe_kind", "allowed_machine_id").contains(reject.field())) {
                return "RTS-PLAN-005";
            }
        }
        return "RTS-PLAN-004";
    }

    private static boolean hasCode(List<PlanDiagnostic> diagnostics, String code) {
        for (PlanDiagnostic diagnostic : diagnostics) if (code.equals(diagnostic.code())) return true;
        return false;
    }

    private static void addPortEvidence(List<PortConstraintEvidence> out, List<PlanDiagnostic> diagnostics,
            Set<PortId> requiredPorts, List<BatchChain> chains, boolean feasible) {
        PlanDiagnostic conflict = null;
        for (PlanDiagnostic diagnostic : diagnostics) {
            if (PlanCoreDiagnostics.SHARED_PORT.equals(diagnostic.code())) { conflict = diagnostic; break; }
        }
        boolean sharedChains = chains.stream().anyMatch(BatchChain::sharedPort);
        if (conflict != null) {
            Map<String, Object> args = conflict.args();
            int capacity = intArg(args.get("capacity"));
            int demand = intArg(args.get("demand"));
            String reason = args.get("reason") instanceof String s && !s.isBlank() ? s : conflict.messageKey();
            PortConstraintEvidence evidence = new PortConstraintEvidence(true, false,
                    PlanCoreDiagnostics.SHARED_PORT, reason, requiredPorts, chains, capacity, demand);
            if (!out.contains(evidence)) out.add(evidence);
        } else if (feasible && sharedChains) {
            PortConstraintEvidence evidence = new PortConstraintEvidence(true, true, "", "", requiredPorts,
                    chains, -1, -1);
            if (!out.contains(evidence)) out.add(evidence);
        }
    }

    private static int intArg(Object value) {
        if (value instanceof Number number && number.longValue() >= 0L && number.longValue() <= Integer.MAX_VALUE) {
            return number.intValue();
        }
        return -1;
    }
    private void restore(AllocationLedger.Snapshot snapshot,
            LinkedHashSet<ResourceKey> reservedSnapshot) {
        ledger.restore(snapshot);
        reservedTools.clear();
        reservedTools.addAll(reservedSnapshot);
    }

    private ResourceKey missingStageResource(Recipe recipe, Map<ResourceKey, Integer> committed,
            int batches) {
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() == IngredientUse.CONSUME) {
                continue;
            }
            if (CoreStagePass.firstAvailable(ingredient, request.confirmedStock(), committed) == null) {
                List<ResourceKey> candidates = new ArrayList<>();
                candidates.addAll(ingredient.anyOfItems());
                candidates.addAll(ingredient.anyOfFluids());
                candidates.sort(Comparator.comparing(ResourceKey::canonical));
                return candidates.isEmpty() ? null : candidates.get(0);
            }
        }
        if (recipe.fuel() != null) {
            long required = (long) recipe.fuel().minUnitsPerBatch() * batches;
            for (ResourceKey key : allKeys(recipe.fuel().anyOfItems(), recipe.fuel().anyOfFluids())) {
                if ((long) request.confirmedStock().getOrDefault(key, 0)
                        - committed.getOrDefault(key, 0) < required) {
                    return key;
                }
            }
        }
        return null;
    }

    private static List<ResourceKey> allKeys(List<ItemKey> items, List<com.gtnhrts.rts.api.resource.FluidKey> fluids) {
        List<ResourceKey> keys = new ArrayList<>();
        keys.addAll(items);
        keys.addAll(fluids);
        keys.sort(Comparator.comparing(ResourceKey::canonical));
        return keys;
    }

    private static Set<ResourceKey> toolKeys(Recipe recipe) {
        LinkedHashSet<ResourceKey> keys = new LinkedHashSet<>();
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() == IngredientUse.CONSUME) {
                continue;
            }
            keys.addAll(ingredient.anyOfItems());
            keys.addAll(ingredient.anyOfFluids());
        }
        return keys;
    }

    private static List<RouteRejectionReason> rejectionReasons(DirectionDecision decision) {
        TreeSet<RouteRejectionReason> reasons = new TreeSet<>(
                Comparator.comparingInt(Enum::ordinal));
        for (RouteRejection rejection : decision.rejected()) {
            reasons.add(rejection.reason());
        }
        return List.copyOf(reasons);
    }
}
