package com.gtnhrts.rts.autocore.plan.batch;

import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import com.gtnhrts.rts.autocore.plan.core.BatchDecision;
import com.gtnhrts.rts.autocore.plan.core.BatchPlanner;
import com.gtnhrts.rts.autocore.plan.core.BatchRequest;
import com.gtnhrts.rts.autocore.plan.core.BatchShard;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Stateless P057 BatchPlanner implementation for quantum, batches, slots, shards and ports. */
public final class SlotBatchPlanner implements BatchPlanner {

    private final BatchLimits limits;

    public SlotBatchPlanner() {
        this(BatchLimits.standard());
    }

    public SlotBatchPlanner(BatchLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public BatchLimits limits() {
        return limits;
    }

    @Override
    public BatchDecision decide(BatchRequest request) {
        Objects.requireNonNull(request, "request");
        Recipe recipe = request.recipe();
        ResourceKey target = request.targetKey();
        String node = target.canonical();
        for (Station station : request.eligibleStations()) {
            Objects.requireNonNull(station, "eligible station");
        }

        // 1. Per-batch guaranteed/chanced output classification and whole-batch rounding.
        LinkedHashMap<ResourceKey, Integer> guaranteed = new LinkedHashMap<>();
        LinkedHashMap<ResourceKey, Integer> chanced = new LinkedHashMap<>();
        for (OutputSpec output : recipe.outputs()) {
            ResourceKey key = output.item() != null ? output.item() : output.fluid();
            LinkedHashMap<ResourceKey, Integer> destination =
                    output.chanceBp() == 10_000 ? guaranteed : chanced;
            if (!addAmount(destination, key, output.count())) {
                return reject(request, BatchDiagnostics.LIMIT_EXCEEDED,
                        BatchDiagnostics.LIMIT, PlanSeverity.ERROR, Map.of());
            }
        }
        int yieldPerBatch = guaranteed.getOrDefault(target, 0);
        if (yieldPerBatch <= 0) {
            return reject(request, BatchDiagnostics.NO_YIELD, BatchDiagnostics.UNSUPPORTED,
                    PlanSeverity.WARN, Map.of());
        }

        // 2. Validate Q for every consumed input before exposing any partial decision.
        int ingredientIndex = 0;
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() == IngredientUse.CONSUME) {
                QuantumResolution resolution = BatchMath.effectiveQuantum(recipe, ingredient);
                if (!resolution.valid()) {
                    return reject(request, BatchDiagnostics.QUANTUM_INVALID,
                            BatchDiagnostics.QUANTUM, PlanSeverity.WARN,
                            Map.of("ingredientIndex", ingredientIndex));
                }
            }
            ingredientIndex++;
        }

        int batches;
        int surplus;
        try {
            batches = BatchMath.batchesFor(request.neededAmount(), yieldPerBatch, limits);
            surplus = BatchMath.carry(request.neededAmount(), yieldPerBatch);
        } catch (BatchMath.BatchLimitExceededException overflow) {
            return reject(request, BatchDiagnostics.LIMIT_EXCEEDED, BatchDiagnostics.LIMIT,
                    PlanSeverity.ERROR, Map.of("limit", limits.maxBatchesPerStage()));
        } catch (IllegalArgumentException overflow) {
            return reject(request, BatchDiagnostics.LIMIT_EXCEEDED, BatchDiagnostics.LIMIT,
                    PlanSeverity.ERROR, Map.of());
        }

        SlotUsage required;
        try {
            required = SlotLayout.perBatch(recipe);
        } catch (IllegalArgumentException overflow) {
            return reject(request, BatchDiagnostics.LIMIT_EXCEEDED, BatchDiagnostics.LIMIT,
                    PlanSeverity.ERROR, Map.of());
        }
        long slotUnits = (long) required.itemInSlots() + required.itemOutSlots()
                + required.fluidInSlots() + required.fluidOutSlots();
        if (slotUnits > limits.maxSlotUnits()) {
            return reject(request, BatchDiagnostics.SLOT_LIMIT_EXCEEDED,
                    BatchDiagnostics.UNSUPPORTED, PlanSeverity.WARN,
                    Map.of("limit", limits.maxSlotUnits(), "required", (int) Math.min(
                            slotUnits, Integer.MAX_VALUE)));
        }

        // 3. Keep only stations whose per-batch slots/capacity fit. P058 does not re-rank by cost
        //    or eligibility; it preserves request order after removing non-fitting candidates.
        LinkedHashMap<StationId, Station> fittingById = new LinkedHashMap<>();
        for (Station station : request.eligibleStations()) {
            SlotFit fit = SlotLayout.fit(recipe, station, batches);
            if (fit.fits()) {
                fittingById.putIfAbsent(station.id(), station);
            }
        }
        if (fittingById.isEmpty()) {
            return reject(request, BatchDiagnostics.SLOTS_INSUFFICIENT,
                    BatchDiagnostics.MISSING_CAPABILITY, PlanSeverity.WARN, Map.of());
        }
        List<Station> fitting = new ArrayList<>();
        if (request.preferredStation().isPresent()
                && fittingById.containsKey(request.preferredStation().get())) {
            fitting.add(fittingById.get(request.preferredStation().get()));
        }
        for (Station station : fittingById.values()) {
            if (!fitting.contains(station)) {
                fitting.add(station);
            }
        }

        // 4. Bounded shard count and deterministic quotient/remainder distribution.
        int shardCount = Math.min(batches, Math.min(fitting.size(),
                Math.min(limits.maxShards(), Math.max(1, request.remainingStageBudget()))));
        List<Integer> distribution;
        try {
            distribution = BatchMath.shardDistribution(batches, shardCount);
        } catch (IllegalArgumentException invalid) {
            return reject(request, BatchDiagnostics.NO_STATION,
                    BatchDiagnostics.MISSING_CAPABILITY, PlanSeverity.WARN, Map.of());
        }
        ToolDurabilityPlan toolPlan;
        try {
            toolPlan = ToolDurabilityPlan.plan(recipe, batches, distribution);
        } catch (IllegalArgumentException overflow) {
            return reject(request, BatchDiagnostics.LIMIT_EXCEEDED, BatchDiagnostics.LIMIT,
                    PlanSeverity.ERROR, Map.of());
        }
        List<BatchShard> shards = new ArrayList<>(shardCount);
        for (int i = 0; i < shardCount; i++) {
            shards.add(new BatchShard(i, distribution.get(i), fitting.get(i).id(),
                    toolPlan.perShard().get(i).toolUses()));
        }

        // 5. Shared explicit topology constraints; adjacency is never consulted.
        SharedPortConstraint shared;
        SharedPortPlanner.Detailed detailedShared;
        try {
            detailedShared = SharedPortPlanner.constrainDetailed(request, recipe, batches, shards);
            shared = detailedShared.constraint();
        } catch (IllegalArgumentException invalid) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("resource", node);
            args.put("stageIndex", request.stageIndex());
            args.put("reason", BatchDiagnostics.UNKNOWN_PORT);
            PlanDiagnostic diagnostic = BatchDiagnostics.diagnostic(BatchDiagnostics.SHARED_PORT,
                    PlanSeverity.WARN, BatchDiagnostics.UNKNOWN_PORT, node, args);
            return BatchDecision.rejected(BatchDiagnostics.UNKNOWN_PORT, null, List.of(diagnostic));
        }
        if (!shared.feasible()) {
            PlanDiagnostic diagnostic = BatchDiagnostics.diagnostic(BatchDiagnostics.SHARED_PORT,
                    PlanSeverity.WARN, shared.reason(), node,
                    detailedShared.diagnosticArgs());
            // P057 BatchDecision currently whitelists 002/005/010/016 only. Keep 015 authoritative
            // in diagnostics and record NEED_SHARED_CHANGE(P058,P057) in the handoff; once P057
            // admits 015 this single branch flips to decision.code()=015 without changing callers.
            return BatchDecision.rejected(shared.reason(), null, List.of(diagnostic));
        }

        // 6. Serial chains: shared output/heterogeneous shared input from topology; TOOL usage is
        //    conservatively serialized because BatchRequest exposes no tool-copy count.
        LinkedHashMap<String, BatchChain> chainByPair = new LinkedHashMap<>();
        for (BatchChain chain : shared.chains()) {
            chainByPair.put(chain.fromShard() + "|" + chain.toShard(), chain);
        }
        if (!toolPlan.tools().isEmpty() && shardCount > 1) {
            for (int i = 1; i < shardCount; i++) {
                String key = (i - 1) + "|" + i;
                BatchChain existing = chainByPair.get(key);
                if (existing == null) {
                    chainByPair.put(key, new BatchChain(i - 1, i, false));
                }
            }
        }
        List<BatchChain> chains = new ArrayList<>(chainByPair.values());
        chains.sort(Comparator.comparingInt(BatchChain::fromShard)
                .thenComparingInt(BatchChain::toShard).thenComparing(BatchChain::sharedPort));
        ShardPlan shardPlan = ShardPlan.of(shards, chains);

        // 7. Per-batch consumed quantities include every CONSUME candidate; non-consumed
        //    TOOL/CATALYST/CIRCUIT never enter consumed. P057 allocation selects the actual key.
        LinkedHashMap<ResourceKey, Integer> perBatchConsumed = new LinkedHashMap<>();
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() != IngredientUse.CONSUME) {
                continue;
            }
            List<ResourceKey> alternatives = new ArrayList<>();
            alternatives.addAll(ingredient.anyOfItems());
            alternatives.addAll(ingredient.anyOfFluids());
            alternatives.sort(Comparator.comparing(ResourceKey::canonical));
            for (ResourceKey key : alternatives) {
                if (!addAmount(perBatchConsumed, key, ingredient.count())) {
                    return reject(request, BatchDiagnostics.LIMIT_EXCEEDED,
                            BatchDiagnostics.LIMIT, PlanSeverity.ERROR, Map.of());
                }
            }
        }

        EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
        if (hasFluid(recipe)) {
            flags.add(StageFlag.FLUID);
        }
        if (recipe.flags().contains(RecipeFlag.RECYCLE)
                || recipe.flags().contains(RecipeFlag.DISASSEMBLY)) {
            flags.add(StageFlag.RECYCLE);
        }
        if (chains.stream().anyMatch(BatchChain::sharedPort)) {
            flags.add(StageFlag.SHARED_PORT);
        }
        return BatchDecision.feasible(batches, yieldPerBatch, surplus, true,
                shardPlan.shards(), perBatchConsumed, guaranteed, chanced, toolPlan.tools(),
                toolPlan.usesPerBatch(), toolPlan.totalUses(), flags, shared.requiredPorts(),
                shardPlan.chains(), List.of());
    }

    private static BatchDecision reject(BatchRequest request, String reason, String code,
            PlanSeverity severity, Map<String, Object> args) {
        PlanDiagnostic diagnostic = BatchDiagnostics.diagnostic(code, severity, reason,
                request.targetKey().canonical(), args);
        return BatchDecision.rejected(reason, code, List.of(diagnostic));
    }

    private static boolean addAmount(Map<ResourceKey, Integer> map, ResourceKey key, int amount) {
        long total = (long) map.getOrDefault(key, 0) + amount;
        if (total > Integer.MAX_VALUE) {
            return false;
        }
        map.put(key, (int) total);
        return true;
    }

    private static boolean hasFluid(Recipe recipe) {
        for (Ingredient ingredient : recipe.inputs()) {
            if (!ingredient.anyOfFluids().isEmpty()) {
                return true;
            }
        }
        for (OutputSpec output : recipe.outputs()) {
            if (output.fluid() != null) {
                return true;
            }
        }
        return recipe.fuel() != null && !recipe.fuel().anyOfFluids().isEmpty();
    }
}
