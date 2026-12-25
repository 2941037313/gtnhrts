package com.gtnhrts.rts.autocore.recipe.model;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Stateless validation + normalization of C04/P005 recipe values. */
public final class RecipeModelNormalizer {
    private RecipeModelNormalizer() { }

    public static RecipeModelResult normalize(Recipe raw, RecipeModelLimits limits) {
        if (limits == null) throw new IllegalArgumentException("limits must not be null");
        if (raw == null) {
            return rejected(RecipeModelDiagnostics.invalid("recipe_null", "recipe", Map.of()));
        }
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        String node = raw.id() == null ? "recipe" : raw.id().canonical();
        if (raw.id() == null || raw.id().canonical().isEmpty()
                || raw.id().canonical().length() > limits.maxStringChars()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("id_invalid", node,
                    Map.of("max", limits.maxStringChars())));
        }
        if (raw.sourceId() == null || raw.sourceId().isEmpty()
                || raw.sourceId().length() > limits.maxStringChars()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("source_invalid", node,
                    Map.of("max", limits.maxStringChars())));
        }
        if (raw.machineGroup() == null || raw.machineGroup().isEmpty()
                || raw.machineGroup().length() > limits.maxStringChars()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("machine_group_invalid", node,
                    Map.of("max", limits.maxStringChars())));
        }
        if (raw.kind() == null) diagnostics.add(RecipeModelDiagnostics.invalid("kind_invalid", node, Map.of()));
        if (raw.durationTicks() < 0) diagnostics.add(RecipeModelDiagnostics.invalid("duration_invalid", node, Map.of()));
        if (raw.flags() == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("flags_invalid", node, Map.of()));
        } else {
            for (RecipeFlag flag : raw.flags()) {
                if (flag == null) { diagnostics.add(RecipeModelDiagnostics.invalid("flags_invalid", node, Map.of())); break; }
            }
        }
        List<Ingredient> normalizedInputs = new ArrayList<>();
        List<Ingredient> inputs = raw.inputs();
        if (inputs == null || inputs.isEmpty()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("inputs_invalid", node, Map.of("min", 1)));
        } else if (inputs.size() > limits.maxInputs()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("inputs_limit", node,
                    Map.of("max", limits.maxInputs(), "actual", inputs.size())));
        } else {
            for (int i = 0; i < inputs.size(); i++) {
                Ingredient normalized = normalizeIngredient(inputs.get(i), limits, node, i, diagnostics);
                if (normalized != null) normalizedInputs.add(normalized);
            }
        }
        List<OutputSpec> normalizedOutputs = new ArrayList<>();
        List<OutputSpec> outputs = raw.outputs();
        if (outputs == null || outputs.isEmpty()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("outputs_invalid", node, Map.of("min", 1)));
        } else if (outputs.size() > limits.maxOutputs()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("outputs_limit", node,
                    Map.of("max", limits.maxOutputs(), "actual", outputs.size())));
        } else {
            int primary = 0;
            for (int i = 0; i < outputs.size(); i++) {
                OutputSpec output = outputs.get(i);
                if (!validOutput(output)) {
                    diagnostics.add(RecipeModelDiagnostics.invalid("output_invalid", node, Map.of("index", i)));
                    continue;
                }
                if (output.role() == OutputRole.PRIMARY) primary++;
                normalizedOutputs.add(new OutputSpec(output.item(), output.fluid(), output.count(),
                        output.chanceBp(), output.role()));
            }
            if (primary > 1) diagnostics.add(RecipeModelDiagnostics.invalid("primary_output_conflict", node,
                    Map.of("count", primary)));
        }
        RecipeConditions conditions = normalizeConditions(raw.conditions(), limits, node, diagnostics);
        FuelSpec fuel = raw.fuel();
        FuelSpec normalizedFuel = null;
        if (fuel != null) normalizedFuel = normalizeFuel(fuel, limits, node, diagnostics);
        if (!diagnostics.isEmpty()) return rejected(diagnostics.toArray(PlanDiagnostic[]::new));
        TreeSet<RecipeFlag> flags = new TreeSet<>(Comparator.comparing(Enum::name));
        flags.addAll(raw.flags());
        Recipe normalized = new Recipe(raw.id(), raw.sourceId(), raw.kind(), raw.machineGroup(),
                List.copyOf(normalizedInputs), List.copyOf(normalizedOutputs), conditions,
                normalizedFuel, raw.durationTicks(), flags);
        return new RecipeModelResult(true, normalized, List.of());
    }

    private static Ingredient normalizeIngredient(Ingredient in, RecipeModelLimits limits,
            String node, int index, List<PlanDiagnostic> diagnostics) {
        if (in == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_invalid", node, Map.of("index", index)));
            return null;
        }
        boolean valid = true;
        List<ItemKey> items = in.anyOfItems();
        List<FluidKey> fluids = in.anyOfFluids();
        if (items == null || fluids == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_alternatives", node, Map.of("index", index)));
            valid = false;
        } else {
            LinkedHashSet<ItemKey> uniqueItems = new LinkedHashSet<>();
            for (ItemKey key : items) {
                if (key == null) { valid = false; break; }
                uniqueItems.add(key);
            }
            Set<FluidKey> uniqueFluids = new LinkedHashSet<>();
            for (FluidKey key : fluids) {
                if (key == null) { valid = false; break; }
                uniqueFluids.add(key);
            }
            if (uniqueItems.isEmpty() && uniqueFluids.isEmpty()) {
                diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_alternatives", node, Map.of("index", index)));
                valid = false;
            } else if (uniqueItems.size() + uniqueFluids.size() > limits.maxAlternatives()) {
                diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_alternatives_limit", node,
                        Map.of("index", index, "max", limits.maxAlternatives(),
                                "actual", uniqueItems.size() + uniqueFluids.size())));
                valid = false;
            }
        }
        if (in.use() == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_use", node, Map.of("index", index)));
            valid = false;
        } else {
            if (in.consumeChanceBp() < 0 || in.consumeChanceBp() > 10_000) {
                diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_chance", node, Map.of("index", index)));
                valid = false;
            }
            if (in.count() < 0 || in.toolUsesPerBatch() < 0 || in.batchQuantum() < 0) {
                diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_invalid", node, Map.of("index", index)));
                valid = false;
            }
            switch (in.use()) {
                case CONSUME -> {
                    if (in.count() <= 0 || in.toolUsesPerBatch() != 0) {
                        diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_count", node, Map.of("index", index)));
                        valid = false;
                    }
                }
                case CIRCUIT -> {
                    if (in.count() != 0 || in.toolUsesPerBatch() != 0) {
                        diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_count", node, Map.of("index", index)));
                        valid = false;
                    }
                }
                case TOOL -> {
                    if (in.toolUsesPerBatch() <= 0) {
                        diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_tool", node, Map.of("index", index)));
                        valid = false;
                    }
                }
                case CATALYST -> {
                    if (in.toolUsesPerBatch() != 0) {
                        diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_tool", node, Map.of("index", index)));
                        valid = false;
                    }
                }
            }
            if (in.use() != IngredientUse.CONSUME && in.consumeChanceBp() != 0) {
                diagnostics.add(RecipeModelDiagnostics.invalid("ingredient_chance", node, Map.of("index", index)));
                valid = false;
            }
            if (in.batchQuantum() > 0 && (in.count() <= 0 || in.count() % in.batchQuantum() != 0)) {
                diagnostics.add(RecipeModelDiagnostics.quantum("ingredient_quantum", node, Map.of("index", index,
                        "count", in.count(), "batchQuantum", in.batchQuantum())));
                valid = false;
            }
            else if (in.count() == 0 && in.batchQuantum() != 0) {
                diagnostics.add(RecipeModelDiagnostics.quantum("ingredient_quantum", node,
                        Map.of("index", index, "count", in.count(), "batchQuantum", in.batchQuantum())));
                valid = false;
            }
        }
        if (!valid) return null;
        return new Ingredient(sortItems(in.anyOfItems()), sortFluids(in.anyOfFluids()), in.count(),
                in.use(), in.consumeChanceBp(), in.batchQuantum(), in.toolUsesPerBatch());
    }

    private static boolean validOutput(OutputSpec output) {
        if (output == null) return false;
        if ((output.item() == null) == (output.fluid() == null)) return false;
        if (output.count() <= 0 || output.chanceBp() < 0 || output.chanceBp() > 10_000) return false;
        return output.role() != null;
    }

    private static RecipeConditions normalizeConditions(RecipeConditions conditions, RecipeModelLimits limits,
            String node, List<PlanDiagnostic> diagnostics) {
        if (conditions == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("conditions_invalid", node, Map.of()));
            return null;
        }
        if (conditions.minTier() < 0 || conditions.requiredHeatK() < 0 || conditions.requiredCircuit() < -1) {
            diagnostics.add(RecipeModelDiagnostics.invalid("conditions_invalid", node, Map.of()));
        }
        List<ItemKey> controllers = conditions.controllerAnyOf();
        Set<String> machineIds = conditions.allowedMachineIds();
        if (controllers == null || machineIds == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("conditions_invalid", node, Map.of()));
            return null;
        }
        LinkedHashSet<ItemKey> uniqueControllers = new LinkedHashSet<>();
        boolean controllersOk = true;
        for (ItemKey key : controllers) {
            if (key == null || key.canonical().length() > limits.maxStringChars()) {
                controllersOk = false;
                break;
            }
            uniqueControllers.add(key);
        }
        if (!controllersOk || uniqueControllers.size() > limits.maxIds()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("controller_invalid", node,
                    Map.of("max", limits.maxIds(), "actual", uniqueControllers.size())));
        }
        TreeSet<String> cleanIds = new TreeSet<>();
        boolean idsOk = true;
        for (String id : machineIds) {
            if (id == null || id.isEmpty() || id.length() > limits.maxStringChars()) { idsOk = false; break; }
            cleanIds.add(id);
        }
        if (!idsOk || machineIds.size() > limits.maxIds()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("machine_ids_invalid", node,
                    Map.of("max", limits.maxIds(), "actual", machineIds.size())));
        }
        List<ItemKey> sortedControllers = new ArrayList<>(uniqueControllers);
        sortedControllers.sort(Comparator.comparing(ItemKey::canonical));
        return new RecipeConditions(conditions.minTier(), conditions.requiredHeatK(), conditions.cleanroom(),
                conditions.requiredCircuit(), sortedControllers, cleanIds,
                conditions.requireFormedStructure(), conditions.requireMaintenance());
    }

    private static FuelSpec normalizeFuel(FuelSpec fuel, RecipeModelLimits limits, String node,
            List<PlanDiagnostic> diagnostics) {
        if (fuel.anyOfItems() == null || fuel.anyOfFluids() == null) {
            diagnostics.add(RecipeModelDiagnostics.invalid("fuel_invalid", node, Map.of()));
            return null;
        }
        LinkedHashSet<ItemKey> items = new LinkedHashSet<>();
        LinkedHashSet<FluidKey> fluids = new LinkedHashSet<>();
        boolean ok = true;
        for (ItemKey key : fuel.anyOfItems()) {
            if (key == null) { ok = false; break; }
            items.add(key);
        }
        for (FluidKey key : fuel.anyOfFluids()) {
            if (key == null) { ok = false; break; }
            fluids.add(key);
        }
        if (!ok || (items.isEmpty() && fluids.isEmpty())) {
            diagnostics.add(RecipeModelDiagnostics.invalid("fuel_alternatives", node, Map.of()));
            return null;
        }
        if (items.size() + fluids.size() > limits.maxAlternatives()) {
            diagnostics.add(RecipeModelDiagnostics.invalid("fuel_limit", node,
                    Map.of("max", limits.maxAlternatives(), "actual", items.size() + fluids.size())));
        }
        if (fuel.minUnitsPerBatch() <= 0 || fuel.burnTicksPerUnit() <= 0) {
            diagnostics.add(RecipeModelDiagnostics.invalid("fuel_duration", node, Map.of()));
        }
        List<ItemKey> sortedItems = sortItems(items);
        List<FluidKey> sortedFluids = sortFluids(fluids);
        return new FuelSpec(sortedItems, sortedFluids, fuel.minUnitsPerBatch(), fuel.burnTicksPerUnit(),
                fuel.residualAllowed());
    }

    static List<ItemKey> sortItems(Iterable<ItemKey> keys) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        java.util.Map<String, ItemKey> byCanonical = new java.util.HashMap<>();
        for (ItemKey key : keys) {
            if (key == null || !seen.add(key.canonical())) continue;
            byCanonical.put(key.canonical(), key);
        }
        List<String> sorted = new ArrayList<>(seen);
        java.util.Collections.sort(sorted);
        List<ItemKey> out = new ArrayList<>();
        for (String canonical : sorted) out.add(byCanonical.get(canonical));
        return List.copyOf(out);
    }

    static List<FluidKey> sortFluids(Iterable<FluidKey> keys) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        java.util.Map<String, FluidKey> byCanonical = new java.util.HashMap<>();
        for (FluidKey key : keys) {
            if (key == null || !seen.add(key.canonical())) continue;
            byCanonical.put(key.canonical(), key);
        }
        List<String> sorted = new ArrayList<>(seen);
        java.util.Collections.sort(sorted);
        List<FluidKey> out = new ArrayList<>();
        for (String canonical : sorted) out.add(byCanonical.get(canonical));
        return List.copyOf(out);
    }

    private static RecipeModelResult rejected(PlanDiagnostic... diagnostics) {
        return new RecipeModelResult(false, null, List.of(diagnostics));
    }
}
