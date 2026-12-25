package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Minimal deterministic default for the P058 batch seam. It performs integer batch rounding
 * and simple slot checks only; shard splitting and shared-port capacity are P058's job.
 */
public final class CoreBatchPlanner implements BatchPlanner {

    @Override
    public BatchDecision decide(BatchRequest request) {
        Recipe recipe = request.recipe();
        ResourceKey target = request.targetKey();
        if (request.remainingStageBudget() <= 0) {
            return BatchDecision.rejected("budget_exhausted", PlanCoreDiagnostics.BUDGET_EXHAUSTED,
                    List.of(PlanCoreDiagnostics.diagnostic(PlanCoreDiagnostics.BUDGET_EXHAUSTED,
                            PlanSeverity.ERROR, "budget_exhausted", target.canonical(), Map.of())));
        }
        int guaranteedYield = 0;
        int chancedYield = 0;
        boolean probabilisticOnly = true;
        Map<ResourceKey, Integer> guaranteed = new LinkedHashMap<>();
        Map<ResourceKey, Integer> chanced = new LinkedHashMap<>();
        for (OutputSpec output : recipe.outputs()) {
            ResourceKey key = output.item() != null ? output.item() : output.fluid();
            if (output.chanceBp() == 10_000) {
                add(guaranteed, key, output.count());
                if (key.equals(target)) {
                    guaranteedYield += output.count();
                }
            } else {
                add(chanced, key, output.count());
                if (key.equals(target)) {
                    chancedYield += output.count();
                }
            }
        }
        if (guaranteedYield <= 0) {
            if (chancedYield <= 0) {
                return BatchDecision.rejected("no_target_output", PlanCoreDiagnostics.UNSUPPORTED,
                        List.of());
            }
            if (!request.policy().allowChancedTarget()) {
                return BatchDecision.rejected("chanced_target_disallowed",
                        PlanCoreDiagnostics.UNSUPPORTED, List.of());
            }
        } else {
            probabilisticOnly = false;
        }
        int yield = guaranteedYield > 0 ? guaranteedYield : chancedYield;
        long batchesLong = ((long) request.neededAmount() + yield - 1L) / yield;
        if (batchesLong <= 0 || batchesLong > Integer.MAX_VALUE) {
            return BatchDecision.rejected("batch_overflow", PlanCoreDiagnostics.BUDGET_EXHAUSTED,
                    List.of());
        }
        int batches = (int) batchesLong;
        long produced = batchesLong * yield;
        if (produced > Integer.MAX_VALUE) {
            return BatchDecision.rejected("batch_overflow", PlanCoreDiagnostics.BUDGET_EXHAUSTED,
                    List.of());
        }
        int surplus = (int) produced - request.neededAmount();
        boolean stationFits = false;
        for (Station station : request.eligibleStations()) {
            if (slotsFit(station, recipe)) {
                stationFits = true;
                break;
            }
        }
        if (!stationFits) {
            return BatchDecision.rejected("station_slots", "RTS-PLAN-005", List.of());
        }
        Map<ResourceKey, Integer> perBatchConsumed = new LinkedHashMap<>();
        int toolUsesPerBatch = 0;
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() == IngredientUse.CONSUME) {
                List<ResourceKey> alternatives = alternatives(ingredient);
                if (alternatives.size() == 1) {
                    add(perBatchConsumed, alternatives.get(0), ingredient.count());
                }
            } else if (ingredient.use() == IngredientUse.TOOL) {
                toolUsesPerBatch = saturatedAdd(toolUsesPerBatch, ingredient.toolUsesPerBatch());
            }
        }
        long totalToolUsesLong = (long) toolUsesPerBatch * batches;
        if (totalToolUsesLong > Integer.MAX_VALUE) {
            return BatchDecision.rejected("batch_overflow", PlanCoreDiagnostics.BUDGET_EXHAUSTED,
                    List.of());
        }
        EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
        if (probabilisticOnly) {
            flags.add(StageFlag.PROBABILISTIC);
        }
        if (recipe.flags().contains(com.gtnhrts.rts.api.recipe.RecipeFlag.RECYCLE)
                || recipe.flags().contains(com.gtnhrts.rts.api.recipe.RecipeFlag.DISASSEMBLY)) {
            flags.add(StageFlag.RECYCLE);
        }
        if (hasFluid(recipe)) {
            flags.add(StageFlag.FLUID);
        }
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        if (probabilisticOnly) {
            diagnostics.add(PlanCoreDiagnostics.diagnostic(PlanCoreDiagnostics.CHANCED_TARGET,
                    PlanSeverity.WARN, "chanced_target", target.canonical(), Map.of()));
        }
        BatchShard shard = new BatchShard(0, batches, request.preferredStation().orElse(null),
                (int) totalToolUsesLong);
        return BatchDecision.feasible(batches, yield, surplus, true, List.of(shard),
                perBatchConsumed, guaranteed, chanced, List.of(), toolUsesPerBatch,
                (int) totalToolUsesLong, flags, Set.of(), List.of(), diagnostics);
    }

    /**
     * Default effective batch quantum: explicit ingredient quantum wins; otherwise solid
     * machine/smeltery quantities use their per-batch count and all other inputs use one.
     */
    public static int effectiveQuantum(Recipe recipe) {
        int quantum = 1;
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() != IngredientUse.CONSUME) {
                continue;
            }
            int local = ingredient.batchQuantum();
            if (local <= 0) {
                boolean solidWork = recipe.kind() == RecipeKind.MACHINE
                        || recipe.kind() == RecipeKind.SMELTERY;
                if (solidWork && !ingredient.anyOfItems().isEmpty()
                        && ingredient.anyOfFluids().isEmpty()) {
                    local = ingredient.count();
                } else {
                    local = 1;
                }
            }
            quantum = lcm(quantum, local);
        }
        return quantum <= 0 ? 1 : quantum;
    }

    static List<ResourceKey> alternatives(Ingredient ingredient) {
        List<ResourceKey> keys = new ArrayList<>();
        keys.addAll(ingredient.anyOfItems());
        keys.addAll(ingredient.anyOfFluids());
        return keys;
    }

    private static boolean slotsFit(Station station, Recipe recipe) {
        MachineSpec spec = station.spec();
        MachineCapability capability = station.capability();
        int itemIn = Math.min(spec.itemInSlots(), capability.itemInSlots());
        int itemOut = Math.min(spec.itemOutSlots(), capability.itemOutSlots());
        int fluidIn = Math.min(spec.fluidInSlots(), capability.fluidInSlots());
        int fluidOut = Math.min(spec.fluidOutSlots(), capability.fluidOutSlots());
        int itemInputs = 0;
        int fluidInputs = 0;
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.anyOfItems().isEmpty()) {
                fluidInputs++;
            } else if (ingredient.anyOfFluids().isEmpty()) {
                itemInputs++;
            } else {
                itemInputs++;
                fluidInputs++;
            }
        }
        int itemOutputs = 0;
        int fluidOutputs = 0;
        for (OutputSpec output : recipe.outputs()) {
            if (output.item() != null) {
                itemOutputs++;
            } else {
                fluidOutputs++;
            }
        }
        return itemInputs <= itemIn && fluidInputs <= fluidIn
                && itemOutputs <= itemOut && fluidOutputs <= fluidOut;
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
        return false;
    }

    private static void add(Map<ResourceKey, Integer> map, ResourceKey key, int amount) {
        long total = (long) map.getOrDefault(key, 0) + amount;
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("amount overflow");
        }
        map.put(key, (int) total);
    }

    private static int saturatedAdd(int left, int right) {
        long total = (long) left + right;
        return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
    }

    private static int lcm(int a, int b) {
        if (a <= 0 || b <= 0) {
            return 1;
        }
        long value = (long) (a / gcd(a, b)) * b;
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int next = a % b;
            a = b;
            b = next;
        }
        return a;
    }
}
