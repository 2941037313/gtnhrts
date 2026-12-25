package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

public final class DirectionFilter {
    private DirectionFilter() { }

    public static DirectionDecision evaluate(RecipeCatalog catalog, DirectionContext context) {
        if (catalog == null) throw new IllegalArgumentException("catalog must not be null");
        if (context == null) throw new IllegalArgumentException("context must not be null");
        ResourceKey target = context.targetKey();
        PlanPolicy policy = context.policy();
        LinkedHashMap<RecipeId, Recipe> candidates = new LinkedHashMap<>();
        for (Recipe recipe : catalog.byOutput(target)) {
            if (recipe != null && recipe.id() != null) candidates.putIfAbsent(recipe.id(), recipe);
        }
        RecipeId pin = policy.pins().get(target);
        LinkedHashMap<String, RouteOption> eligible = new LinkedHashMap<>();
        LinkedHashMap<String, RouteRejection> rejected = new LinkedHashMap<>();
        LinkedHashSet<String> diagnosticNodes = new LinkedHashSet<>();
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        if (pin != null) {
            for (Recipe recipe : candidates.values()) {
                if (recipe.id().equals(pin)) continue;
                if (!isValidRecipe(recipe)) {
                    reject(rejected, recipe.id(), RouteRejectionReason.INVALID_RECIPE);
                    invalidDiagnostic(recipe.id(), diagnostics, diagnosticNodes);
                } else {
                    reject(rejected, recipe.id(), RouteRejectionReason.PIN_DISABLED);
                }
            }
            Optional<Recipe> pinnedOptional = catalog.byId(pin);
            if (pinnedOptional.isEmpty()) {
                reject(rejected, pin, RouteRejectionReason.PIN_INFEASIBLE);
            } else {
                Recipe pinned = pinnedOptional.get();
                if (pinned == null || pinned.id() == null) {
                    reject(rejected, pin, RouteRejectionReason.PIN_INFEASIBLE);
                } else if (!isValidRecipe(pinned)) {
                    reject(rejected, pinned.id(), RouteRejectionReason.INVALID_RECIPE);
                    invalidDiagnostic(pinned.id(), diagnostics, diagnosticNodes);
                } else {
                    Eval eval = evaluateCandidate(pinned, context, true);
                    if (eval.option() != null) {
                        eligible.put(eval.option().recipe().id().canonical(), eval.option());
                    } else {
                        // A pinned route rejected by any rule is infeasible; never relax the pin.
                        // Reserved-tool protection keeps its specific reason (never waived by pin).
                        RouteRejectionReason reason = eval.reason() == RouteRejectionReason.RESERVED_TOOL_PROTECTED
                                ? RouteRejectionReason.RESERVED_TOOL_PROTECTED
                                : RouteRejectionReason.PIN_INFEASIBLE;
                        reject(rejected, pin, reason);
                    }
                }
            }
        } else {
            for (Recipe recipe : candidates.values()) {
                if (!isValidRecipe(recipe)) {
                    reject(rejected, recipe.id(), RouteRejectionReason.INVALID_RECIPE);
                    invalidDiagnostic(recipe.id(), diagnostics, diagnosticNodes);
                    continue;
                }
                Eval eval = evaluateCandidate(recipe, context, false);
                if (eval.option() != null) {
                    eligible.put(eval.option().recipe().id().canonical(), eval.option());
                } else {
                    reject(rejected, recipe.id(), eval.reason());
                }
            }
        }
        return new DirectionDecision(target, new ArrayList<>(eligible.values()),
                new ArrayList<>(rejected.values()), diagnostics);
    }

    private record Eval(RouteOption option, RouteRejectionReason reason) { }

    private static Eval evaluateCandidate(Recipe recipe, DirectionContext context, boolean pinned) {
        ResourceKey target = context.targetKey();
        Goal goal = context.goal();
        PlanPolicy policy = context.policy();
        if (!hasTargetOutput(recipe, target)) {
            return rejected(RouteRejectionReason.NOT_PRODUCER);
        }
        boolean guaranteed = hasGuaranteedTarget(recipe, target);
        if (!guaranteed && !policy.allowChancedTarget()) {
            return rejected(RouteRejectionReason.CHANCED_TARGET_DISALLOWED);
        }
        boolean probabilistic = !guaranteed;
        Set<RecipeFlag> flags = recipe.flags();
        if (flags.contains(RecipeFlag.PASSIVE_LINE)) return rejected(RouteRejectionReason.PASSIVE_LINE);
        if (flags.contains(RecipeFlag.MANUAL_ONLY)) return rejected(RouteRejectionReason.MANUAL_ONLY);
        boolean recycle = flags.contains(RecipeFlag.RECYCLE) || flags.contains(RecipeFlag.DISASSEMBLY);
        if (recycle) {
            if (!pinned) {
                if (!policy.allowRecycle()) return rejected(RouteRejectionReason.RECYCLE_DISABLED);
                return rejected(RouteRejectionReason.RECYCLE_NOT_PINNED);
            }
            if (!policy.allowRecycle()) return rejected(RouteRejectionReason.PIN_INFEASIBLE);
        }
        if (ProductProtection.isConsumed(recipe, context.reservedToolKeys())) {
            return rejected(RouteRejectionReason.RESERVED_TOOL_PROTECTED);
        }
        if (recycle) {
            // Explicitly pinned recycle + allowRecycle may consume the finished goal/target,
            // but never a reserved tool and never a self-produced non-target byproduct.
            if (consumesOwnNonTargetOutput(recipe, target)) return rejected(RouteRejectionReason.SELF_LOOP);
            return allowed(new RouteOption(recipe, DirectionKind.RECYCLE, true, probabilistic));
        }
        if (ProductProtection.consumesGoal(recipe, goal)) {
            return rejected(RouteRejectionReason.TARGET_PROTECTED);
        }
        if (consumesAnyOwnOutput(recipe)) return rejected(RouteRejectionReason.SELF_LOOP);
        return allowed(new RouteOption(recipe, DirectionKind.FORWARD, pinned, probabilistic));
    }

    private static boolean hasTargetOutput(Recipe recipe, ResourceKey target) {
        for (OutputSpec output : recipe.outputs()) {
            if (output == null) continue;
            if (target.equals(output.item()) || target.equals(output.fluid())) return true;
        }
        return false;
    }
    private static boolean hasGuaranteedTarget(Recipe recipe, ResourceKey target) {
        for (OutputSpec output : recipe.outputs()) {
            if (output == null || output.chanceBp() != 10_000) continue;
            if (target.equals(output.item()) || target.equals(output.fluid())) return true;
        }
        return false;
    }
    private static boolean consumesAnyOwnOutput(Recipe recipe) {
        Set<ResourceKey> ownOutputs = new LinkedHashSet<>();
        for (OutputSpec output : recipe.outputs()) {
            if (output == null) continue;
            if (output.item() != null) ownOutputs.add(output.item());
            if (output.fluid() != null) ownOutputs.add(output.fluid());
        }
        return ProductProtection.isConsumed(recipe, ownOutputs);
    }
    private static boolean consumesOwnNonTargetOutput(Recipe recipe, ResourceKey target) {
        Set<ResourceKey> otherOutputs = new LinkedHashSet<>();
        for (OutputSpec output : recipe.outputs()) {
            if (output == null) continue;
            if (output.item() != null && !target.equals(output.item())) otherOutputs.add(output.item());
            if (output.fluid() != null && !target.equals(output.fluid())) otherOutputs.add(output.fluid());
        }
        return ProductProtection.isConsumed(recipe, otherOutputs);
    }
    private static Eval allowed(RouteOption option) { return new Eval(option, null); }
    private static Eval rejected(RouteRejectionReason reason) { return new Eval(null, reason); }

    private static void reject(Map<String, RouteRejection> rejected, RecipeId id, RouteRejectionReason reason) {
        rejected.putIfAbsent(id.canonical() + "\u0000" + reason.name(), new RouteRejection(id, reason));
    }
    private static void invalidDiagnostic(RecipeId id, List<PlanDiagnostic> diagnostics,
            Set<String> nodes) {
        if (nodes.add(id.canonical())) {
            diagnostics.add(DirectionDiagnostics.diagnostic("invalid_recipe", id,
                    Map.of("recipeId", id.canonical())));
        }
    }

    /** Structural/normalization validity required before direction rules run. */
    static boolean isValidRecipe(Recipe recipe) {
        if (recipe == null) return false;
        if (recipe.id() == null || recipe.sourceId() == null || recipe.sourceId().isBlank()
                || recipe.kind() == null || recipe.machineGroup() == null || recipe.machineGroup().isBlank()
                || recipe.conditions() == null || recipe.flags() == null || recipe.durationTicks() < 0) {
            return false;
        }
        List<Ingredient> inputs;
        List<OutputSpec> outputs;
        try {
            inputs = recipe.inputs();
            outputs = recipe.outputs();
        } catch (RuntimeException bad) {
            return false;
        }
        if (inputs == null || inputs.isEmpty() || outputs == null || outputs.isEmpty()) return false;
        int primary = 0;
        for (OutputSpec output : outputs) {
            if (output == null) return false;
            if ((output.item() == null) == (output.fluid() == null)) return false;
            if (output.count() <= 0) return false;
            if (output.chanceBp() < 0 || output.chanceBp() > 10_000) return false;
            if (output.role() == null) return false;
            if (output.role() == OutputRole.PRIMARY) primary++;
            ResourceKey key = output.item() != null ? output.item() : output.fluid();
            if (key.canonical() == null || key.canonical().isBlank()) return false;
        }
        if (primary > 1) return false;
        for (Ingredient ingredient : inputs) {
            if (ingredient == null || ingredient.use() == null
                    || ingredient.anyOfItems() == null || ingredient.anyOfFluids() == null) return false;
            if (ingredient.anyOfItems().isEmpty() && ingredient.anyOfFluids().isEmpty()) return false;
            for (ResourceKey key : ProductProtection.ingredientAlternatives(ingredient)) {
                if (key == null || key.canonical() == null || key.canonical().isBlank()) return false;
            }
            if (ingredient.count() < 0 || ingredient.toolUsesPerBatch() < 0 || ingredient.batchQuantum() < 0) {
                return false;
            }
            if (ingredient.consumeChanceBp() < 0 || ingredient.consumeChanceBp() > 10_000) return false;
            switch (ingredient.use()) {
                case CONSUME -> {
                    if (ingredient.count() <= 0 || ingredient.toolUsesPerBatch() != 0) return false;
                }
                case CIRCUIT -> {
                    if (ingredient.count() != 0 || ingredient.toolUsesPerBatch() != 0
                            || ingredient.consumeChanceBp() != 0) return false;
                }
                default -> {
                    if (ingredient.consumeChanceBp() != 0) return false;
                }
            }
            if (ingredient.batchQuantum() > 0
                    && (ingredient.count() <= 0 || ingredient.count() % ingredient.batchQuantum() != 0)) {
                return false;
            }
        }
        if (recipe.conditions().minTier() < 0 || recipe.conditions().requiredHeatK() < 0
                || recipe.conditions().requiredCircuit() < -1
                || recipe.conditions().controllerAnyOf() == null
                || recipe.conditions().allowedMachineIds() == null) return false;
        for (RecipeFlag flag : recipe.flags()) {
            if (flag == null) return false;
        }
        return true;
    }
}
