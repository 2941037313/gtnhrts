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
                    List.of(), List.of(), false, 1, List.of("cycle", "sum:cycle:" + key.canonical())));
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
        if (routes.isEmpty()) {
            failures.add(new FailureEvidence(key, need, ledger.availableRaw(key), depth,
                    ledger.stageCount(), routeReasons, List.of(), List.of(), false, 1,
                    List.of("no_eligible_route", "sum:no_route")));
            return false;
        }
        guard.checkCandidates(routes.size());
        if (guard.stopped()) {
            return false;
        }
        activeKeys.addLast(key);
        try {
            for (RouteOption option : routes) {
                if (guard.stopped()) {
                    break;
                }
                Recipe recipe = option.recipe();
                AllocationLedger.Snapshot routeSnapshot = ledger.snapshot();
                LinkedHashSet<ResourceKey> reservedSnapshot = new LinkedHashSet<>(reservedTools);
                steps.add("route:" + recipe.id().canonical());
                Set<ResourceKey> ownTools = toolKeys(recipe);
                if (ProductProtection.isConsumed(recipe, ownTools)) {
                    attempts.add(new AltAttempt(key, need, false, "reserved_tool_protected"));
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                reservedTools.addAll(ownTools);
                int routeStageIndex = ledger.stageCount();
                guard.checkStages(routeStageIndex + 1);
                if (guard.stopped()) {
                    restore(routeSnapshot, reservedSnapshot);
                    break;
                }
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
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                diagnostics.addAll(batchDecision.diagnostics());
                if (!batchDecision.feasible() || batchDecision.batches() <= 0
                        || batchDecision.yieldPerBatch() <= 0 || !batchDecision.slotFit()
                        || (long) batchDecision.batches() * batchDecision.yieldPerBatch() < need) {
                    attempts.add(new AltAttempt(key, need, false,
                            batchDecision.feasible() ? "batch_yield_insufficient"
                                    : batchDecision.rejectReason()));
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                int quantum = CoreBatchPlanner.effectiveQuantum(recipe);
                SlotAllocator.Result allocation = SlotAllocator.allocate(ledger, recipe,
                        batchDecision.batches(), quantum,
                        (shortageKey, amount) -> ensure(shortageKey, amount, depth + 1));
                attempts.addAll(allocation.attempts());
                if (guard.stopped()) {
                    restore(routeSnapshot, reservedSnapshot);
                    break;
                }
                if (!allocation.success()) {
                    failures.add(new FailureEvidence(allocation.missingResource(),
                            allocation.required(), allocation.available(), depth + 1,
                            ledger.stageCount(), List.of(), allocation.attempts(),
                            stationRejects, allocation.quantumBlocked(), allocation.quantum(),
                            allocation.steps()));
                    attempts.add(new AltAttempt(key, need, false, "slot_allocation_failed"));
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                guard.checkStages(ledger.stageCount() + 1);
                if (guard.stopped()) {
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
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                diagnostics.addAll(stageResult.diagnostics());
                if (!stageResult.feasible()) {
                    ResourceKey missing = missingStageResource(recipe, committed,
                            batchDecision.batches());
                    if (missing != null) {
                        failures.add(new FailureEvidence(missing, need,
                                Math.max(0, ledger.availableRaw(missing)), depth + 1,
                                ledger.stageCount(), List.of(), List.of(), stationRejects, false,
                                quantum, List.of("stage:" + stageResult.rejectReason())));
                    }
                    attempts.add(new AltAttempt(key, need, false, stageResult.rejectReason()));
                    restore(routeSnapshot, reservedSnapshot);
                    continue;
                }
                if (!stageResult.consumed().equals(allocation.consumed())
                        || !stageResult.extraStages().isEmpty()) {
                    attempts.add(new AltAttempt(key, need, false, "stage_hook_unsupported"));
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
                attempts.add(new AltAttempt(key, need, true, "produced"));
                return true;
            }
            failures.add(new FailureEvidence(key, need, ledger.availableRaw(key), depth,
                    ledger.stageCount(), routeReasons, attempts, stationRejects, false, 1,
                    steps));
            return false;
        } finally {
            activeKeys.removeLast();
        }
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
