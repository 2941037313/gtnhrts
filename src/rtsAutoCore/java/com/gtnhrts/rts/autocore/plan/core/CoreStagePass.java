package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Minimal deterministic stage pass: worst-case consumption is supplied by the slot allocator;
 * this pass classifies guaranteed/chanced outputs and checks non-consumed tool, catalyst,
 * circuit and explicit fuel availability. P059/P060 replace only this seam.
 */
public final class CoreStagePass implements StagePass {

    @Override
    public StagePassResult apply(StagePassRequest request) {
        Recipe recipe = request.recipe();
        List<ItemKey> tools = new ArrayList<>();
        long toolUses = 0L;
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient.use() == IngredientUse.CONSUME) {
                continue;
            }
            ResourceKey chosen = firstAvailable(ingredient, request.confirmedStock(),
                    request.committed());
            if (chosen == null) {
                String reason = switch (ingredient.use()) {
                    case TOOL -> "missing_tool";
                    case CATALYST -> "missing_catalyst";
                    case CIRCUIT -> "missing_circuit";
                    default -> "missing_input";
                };
                String code = "RTS-PLAN-008";
                return StagePassResult.rejected(reason, code,
                        List.of(PlanCoreDiagnostics.diagnostic(code,
                                com.gtnhrts.rts.api.plan.PlanSeverity.WARN, reason,
                                recipe.id().canonical(), Map.of())));
            }
            if (chosen instanceof ItemKey item) {
                tools.add(item);
            }
            if (ingredient.use() == IngredientUse.TOOL) {
                long uses = (long) ingredient.toolUsesPerBatch() * request.batches();
                if (uses > Integer.MAX_VALUE || toolUses + uses > Integer.MAX_VALUE) {
                    return StagePassResult.rejected("tool_uses_overflow",
                            PlanCoreDiagnostics.BUDGET_EXHAUSTED, List.of());
                }
                toolUses += uses;
            }
        }
        FuelSpec fuel = recipe.fuel();
        if (fuel != null) {
            boolean fuelAvailable = false;
            for (ItemKey item : fuel.anyOfItems()) {
                if (available(request, item) >= (long) fuel.minUnitsPerBatch() * request.batches()) {
                    fuelAvailable = true;
                    break;
                }
            }
            if (!fuelAvailable) {
                for (FluidKey fluid : fuel.anyOfFluids()) {
                    if (available(request, fluid) >= (long) fuel.minUnitsPerBatch() * request.batches()) {
                        fuelAvailable = true;
                        break;
                    }
                }
            }
            if (!fuelAvailable) {
                String reason = "missing_fuel";
                String code = "RTS-PLAN-009";
                return StagePassResult.rejected(reason, code,
                        List.of(PlanCoreDiagnostics.diagnostic(code,
                                com.gtnhrts.rts.api.plan.PlanSeverity.WARN, reason,
                                recipe.id().canonical(), Map.of())));
            }
        }

        Map<ResourceKey, Integer> guaranteed = new LinkedHashMap<>();
        Map<ResourceKey, Integer> chanced = new LinkedHashMap<>();
        for (OutputSpec output : recipe.outputs()) {
            ResourceKey key = output.item() != null ? output.item() : output.fluid();
            int total = multiplyExact(output.count(), request.batches());
            if (total < 0) {
                return StagePassResult.rejected("output_overflow",
                        PlanCoreDiagnostics.BUDGET_EXHAUSTED, List.of());
            }
            add(guaranteedOr(chanced, output.chanceBp() == 10_000, guaranteed), key, total);
        }
        EnumSet<com.gtnhrts.rts.api.plan.StageFlag> flags =
                EnumSet.noneOf(com.gtnhrts.rts.api.plan.StageFlag.class);
        if (hasFluid(recipe)) {
            flags.add(com.gtnhrts.rts.api.plan.StageFlag.FLUID);
        }
        if (recipe.flags().contains(RecipeFlag.RECYCLE)
                || recipe.flags().contains(RecipeFlag.DISASSEMBLY)) {
            flags.add(com.gtnhrts.rts.api.plan.StageFlag.RECYCLE);
        }
        tools.sort(java.util.Comparator.comparing(ItemKey::canonical));
        return StagePassResult.feasible(request.slotConsumed(), guaranteed, chanced, Map.of(),
                tools, (int) toolUses, flags, Set.of(), List.of(), List.of(), List.of());
    }

    static ResourceKey firstAvailable(Ingredient ingredient, Map<ResourceKey, Integer> stock,
            Map<ResourceKey, Integer> committed) {
        List<ResourceKey> candidates = new ArrayList<>();
        candidates.addAll(ingredient.anyOfItems());
        candidates.addAll(ingredient.anyOfFluids());
        candidates.sort(java.util.Comparator.comparing(ResourceKey::canonical));
        for (ResourceKey key : candidates) {
            int available = stock.getOrDefault(key, 0) - committed.getOrDefault(key, 0);
            if (available > 0) {
                return key;
            }
        }
        return null;
    }

    private static long available(StagePassRequest request, ResourceKey key) {
        return (long) request.confirmedStock().getOrDefault(key, 0)
                - request.committed().getOrDefault(key, 0);
    }

    private static Map<ResourceKey, Integer> guaranteedOr(Map<ResourceKey, Integer> chanced,
            boolean isGuaranteed, Map<ResourceKey, Integer> guaranteed) {
        return isGuaranteed ? guaranteed : chanced;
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

    private static int multiplyExact(int left, int right) {
        long value = (long) left * right;
        return value > Integer.MAX_VALUE ? -1 : (int) value;
    }

    private static void add(Map<ResourceKey, Integer> map, ResourceKey key, int amount) {
        long total = (long) map.getOrDefault(key, 0) + amount;
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("amount overflow");
        }
        map.put(key, (int) total);
    }
}
