package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;

/**
 * Pure probability/worst-case provisioning pass. It never reads a world/stock source, never
 * reserves or consumes inventory, and never predicts a random outcome; all maps are detached
 * snapshots and all diagnostics use C04 codes only.
 */
public final class ProbabilityPlanPass {
    private static final Comparator<ResourceKey> CANONICAL = Comparator.comparing(ResourceKey::canonical);
    public ProbabilityPlanPass() { }

    /** Plan single-candidate inputs only; multi-candidate slots fail closed with RTS-PLAN-002. */
    public ProbabilityPlan plan(ProbabilityInput input) {
        return plan(input, Map.of());
    }

    /**
     * Plan with explicit P057 alternative selections keyed by {@code recipe.inputs()} index.
     * A single unique canonical candidate needs no selection; every multi-candidate CONSUME
     * slot must have one concrete selected key or the plan fails closed with RTS-PLAN-002.
     */
    public ProbabilityPlan plan(ProbabilityInput input, Map<Integer, ResourceKey> selectedAlternatives) {
        if (input == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": input required");
        if (selectedAlternatives == null)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": selectedAlternatives required");
        TreeMap<Integer, ResourceKey> selections = new TreeMap<>();
        for (Map.Entry<Integer, ResourceKey> selection : selectedAlternatives.entrySet()) {
            if (selection.getKey() == null || selection.getKey() < 0 || selection.getKey() >= input.recipe().inputs().size()
                    || selection.getValue() == null)
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": invalid alternative selection");
            selections.put(selection.getKey(), selection.getValue());
        }
        final int stage = input.stageIndex();
        final Recipe recipe = input.recipe();
        final int batches = input.batches();
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
        TreeMap<ResourceKey, Integer> guaranteedRaw = new TreeMap<>(CANONICAL);
        TreeMap<ResourceKey, Integer> chancedRaw = new TreeMap<>(CANONICAL);
        boolean probabilisticOutput = false;
        boolean chancedPrimary = false;
        ResourceKey chancedPrimaryKey = null;
        int chancedPrimaryChance = 0;

        for (OutputSpec output : recipe.outputs()) {
            ResourceKey key = output.item() != null ? output.item() : output.fluid();
            long total = (long) output.count() * batches;
            if (total > Integer.MAX_VALUE) {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED, "output_overflow", stage,
                        key.canonical(), Map.of("count", output.count(), "batches", batches)));
                continue;
            }
            TreeMap<ResourceKey, Integer> target = output.guaranteed() ? guaranteedRaw : chancedRaw;
            long sum = (long) target.getOrDefault(key, 0) + total;
            if (sum > Integer.MAX_VALUE) {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED, "output_amount_overflow", stage,
                        key.canonical(), Map.of("count", output.count(), "batches", batches)));
                continue;
            }
            target.put(key, (int) sum);
            if (!output.guaranteed()) {
                probabilisticOutput = true;
                if (output.role() == OutputRole.PRIMARY && !chancedPrimary) {
                    chancedPrimary = true;
                    chancedPrimaryKey = key;
                    chancedPrimaryChance = output.chanceBp();
                }
            }
        }
        if (probabilisticOutput) flags.add(StageFlag.PROBABILISTIC);
        if (chancedPrimary) {
            Map<String, Object> args = Map.of("chanceBp", chancedPrimaryChance, "batches", batches);
            if (input.allowChancedTarget()) {
                diagnostics.add(ProbabilityCodes.warn(ProbabilityCodes.CHANCED_TARGET, "chanced_target", stage,
                        chancedPrimaryKey.canonical(), args));
            } else {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.CHANCED_TARGET, "chanced_target_not_allowed",
                        stage, chancedPrimaryKey.canonical(), args));
            }
        }
        for (ResourceKey guaranteedKey : guaranteedRaw.keySet()) chancedRaw.remove(guaranteedKey);

        MaterialOutcome material = provisionMaterials(input, diagnostics, flags, selections);

        List<ToolProvision> tools = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : input.toolUses().entrySet()) {
            ItemKey tool = entry.getKey();
            int totalUses = entry.getValue();
            long availableLong = 0L;
            for (ToolStock stock : input.toolStocks()) {
                if (!stock.tool().equals(tool)) continue;
                if (stock.remainingUsesPerItem() < 0) continue; // unknown durability is not available
                availableLong += (long) stock.itemCount() * stock.remainingUsesPerItem();
                if (availableLong > Integer.MAX_VALUE) { availableLong = Integer.MAX_VALUE; break; }
            }
            int available = (int) availableLong;
            int deficit = Math.max(0, totalUses - available);
            boolean replacementRequired = deficit > 0;
            boolean replacementPlanned = replacementRequired && input.toolReplacementRoutes().contains(tool);
            tools.add(new ToolProvision(tool, totalUses, available, deficit, replacementRequired, replacementPlanned));
            if (replacementRequired) flags.add(StageFlag.TOOL_REPLACEMENT);
            if (replacementRequired && !replacementPlanned) {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.TOOL_SHORTAGE, "tool_shortage", stage,
                        tool.canonical(), Map.of("required", totalUses, "available", available, "deficit", deficit)));
            }
        }

        FuelOutcome fuel = provisionFuel(input, diagnostics);

        List<PlanDiagnostic> sorted = ProbabilityCodes.sorted(diagnostics);
        boolean feasible = sorted.stream().noneMatch(d -> d.severity() == PlanSeverity.ERROR);
        String statusCode = ProbabilityCodes.statusCode(sorted);
        if (!feasible) {
            return new ProbabilityPlan(false, stage, Map.of(), Map.of(), Map.of(), tools, fuel.provision,
                    flags, sorted, statusCode);
        }
        return new ProbabilityPlan(true, stage, material.consumed, guaranteedRaw, chancedRaw, tools, fuel.provision,
                flags, sorted, statusCode);
    }

    private static final class MaterialOutcome {
        final Map<ResourceKey, Integer> consumed = new TreeMap<>(CANONICAL);
    }
    private static MaterialOutcome provisionMaterials(ProbabilityInput input, List<PlanDiagnostic> diagnostics,
            EnumSet<StageFlag> flags, Map<Integer, ResourceKey> selections) {
        MaterialOutcome outcome = new MaterialOutcome();
        final int stage = input.stageIndex();
        TreeMap<ResourceKey, Integer> available = new TreeMap<>(CANONICAL);
        TreeSet<ResourceKey> keys = new TreeSet<>(CANONICAL);
        keys.addAll(input.confirmedStock().keySet());
        keys.addAll(input.committedByOtherStages().keySet());
        for (ResourceKey key : keys) {
            long amount = (long) input.confirmedStock().getOrDefault(key, 0)
                    - input.committedByOtherStages().getOrDefault(key, 0);
            if (amount > 0) available.put(key, (int) Math.min(Integer.MAX_VALUE, amount));
        }
        TreeMap<ResourceKey, Integer> needs = new TreeMap<>(CANONICAL);
        List<Ingredient> ingredients = input.recipe().inputs();
        for (int index = 0; index < ingredients.size(); index++) {
            Ingredient ingredient = ingredients.get(index);
            if (ingredient.use() != IngredientUse.CONSUME) continue;
            if (ingredient.consumeChanceBp() > 0 && ingredient.consumeChanceBp() < 10_000)
                flags.add(StageFlag.PROBABILISTIC);
            // Deduplicate candidates by canonical identity. A unique candidate is unambiguous;
            // any multi-candidate slot requires an explicit P057 selection (no local allocation).
            TreeMap<String, ResourceKey> unique = new TreeMap<>();
            for (ItemKey item : ingredient.anyOfItems()) unique.putIfAbsent(item.canonical(), item);
            for (FluidKey fluid : ingredient.anyOfFluids()) unique.putIfAbsent(fluid.canonical(), fluid);
            ResourceKey selected;
            String nodeKey;
            if (unique.isEmpty()) {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED, "missing_alternatives", stage,
                        "material", Map.of("ingredientIndex", index)));
                continue;
            } else if (unique.size() == 1) {
                selected = unique.firstEntry().getValue();
                nodeKey = selected.canonical();
            } else {
                ResourceKey requested = selections.get(index);
                if (requested == null) {
                    diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED,
                            "alternative_selection_required", stage, unique.firstKey(),
                            Map.of("ingredientIndex", index, "candidates", unique.size())));
                    continue;
                }
                selected = unique.get(requested.canonical());
                if (selected == null) {
                    diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED,
                            "alternative_selection_invalid", stage, requested.canonical(),
                            Map.of("ingredientIndex", index, "candidates", unique.size())));
                    continue;
                }
                nodeKey = selected.canonical();
            }
            long provision = ChanceProvisioning.provision(input.batches(), ingredient.consumeChanceBp());
            long needLong = provision * ingredient.count();
            long existing = needs.getOrDefault(selected, 0);
            long totalNeed = needLong + existing;
            if (needLong > Integer.MAX_VALUE || totalNeed > Integer.MAX_VALUE) {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED, "material_amount_overflow", stage,
                        nodeKey, Map.of("batches", input.batches(), "chanceBp", ingredient.consumeChanceBp())));
                continue;
            }
            needs.put(selected, (int) totalNeed);
        }
        TreeSet<ResourceKey> warnedUnconfirmed = new TreeSet<>(CANONICAL);
        for (Map.Entry<ResourceKey, Integer> needEntry : needs.entrySet()) {
            ResourceKey key = needEntry.getKey();
            int need = needEntry.getValue();
            int avail = available.getOrDefault(key, 0);
            int unconfirmed = input.unconfirmedSupply().getOrDefault(key, 0);
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("required", need);
            args.put("available", avail);
            if (unconfirmed > 0) args.put("unconfirmed", unconfirmed);
            if (avail >= need) {
                outcome.consumed.put(key, need);
                if (unconfirmed > 0) {
                    diagnostics.add(ProbabilityCodes.warn(ProbabilityCodes.UNCONFIRMED_SUPPLY,
                            "unconfirmed_supply_ignored", stage, key.canonical(), args));
                    warnedUnconfirmed.add(key);
                }
            } else if (unconfirmed > 0) {
                // The confirmed stock is short but the key has an unconfirmed supply: this is a
                // dependency on unconfirmed supply (014), never a confirmed-material shortage 007.
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNCONFIRMED_SUPPLY,
                        "unconfirmed_supply_required", stage, key.canonical(), args));
            } else {
                diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.MATERIAL_SHORTAGE, "material_shortage",
                        stage, key.canonical(), args));
            }
        }
        // Any other positive unconfirmed supply is ignored stock, reported as 014 WARN; it
        // never changes available or consumed. It may coexist with 007 ERROR on another key.
        for (Map.Entry<ResourceKey, Integer> entry : input.unconfirmedSupply().entrySet()) {
            ResourceKey key = entry.getKey();
            int amount = entry.getValue();
            if (amount <= 0 || warnedUnconfirmed.contains(key)) continue;
            if (needs.containsKey(key) && needs.get(key) > available.getOrDefault(key, 0)) continue;
            Map<String, Object> args = Map.of("unconfirmed", amount);
            diagnostics.add(ProbabilityCodes.warn(ProbabilityCodes.UNCONFIRMED_SUPPLY, "unconfirmed_supply_ignored",
                    stage, key.canonical(), args));
        }
        return outcome;
    }

    private static final class FuelOutcome {
        final FuelProvision provision;
        final boolean hasError;
        FuelOutcome(FuelProvision provision, boolean hasError) { this.provision = provision; this.hasError = hasError; }
    }
    private static FuelOutcome provisionFuel(ProbabilityInput input, List<PlanDiagnostic> diagnostics) {
        FuelSpec spec = input.recipe().fuel();
        if (spec == null) return new FuelOutcome(FuelProvision.none(), false);
        final int stage = input.stageIndex();
        TreeMap<String, ResourceKey> uniqueFuel = new TreeMap<>();
        for (ItemKey item : spec.anyOfItems()) uniqueFuel.putIfAbsent(item.canonical(), item);
        for (FluidKey fluid : spec.anyOfFluids()) uniqueFuel.putIfAbsent(fluid.canonical(), fluid);
        List<ResourceKey> fuelKeys = new ArrayList<>(uniqueFuel.values());
        int burn = spec.burnTicksPerUnit();
        if (burn <= 0 || spec.minUnitsPerBatch() <= 0) {
            diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.FUEL_SHORTAGE, "fuel_unmodeled", stage,
                    "fuel", Map.of("burnTicksPerUnit", burn)));
            return new FuelOutcome(new FuelProvision(fuelKeys, 0, input.batches(), 0, 0, 0, 0, 0,
                    spec.residualAllowed(), Math.max(0, burn)), true);
        }
        long ceilPerBatch = ((long) input.recipe().durationTicks() + burn - 1L) / burn;
        long unitsPerBatchLong = Math.max(spec.minUnitsPerBatch(), ceilPerBatch);
        if (unitsPerBatchLong > Integer.MAX_VALUE) {
            diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED, "fuel_amount_overflow", stage,
                    "fuel", Map.of("durationTicks", input.recipe().durationTicks())));
            return new FuelOutcome(FuelProvision.none(), true);
        }
        int unitsPerBatch = (int) unitsPerBatchLong;
        long baseUnitsLong = (long) unitsPerBatch * input.batches();
        long minUnitsLong = (long) spec.minUnitsPerBatch() * input.batches();
        long requiredBurnLong = (long) input.recipe().durationTicks() * input.batches();
        if (baseUnitsLong > Integer.MAX_VALUE || minUnitsLong > Integer.MAX_VALUE
                || requiredBurnLong > Integer.MAX_VALUE) {
            diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.UNSUPPORTED, "fuel_overflow", stage,
                    "fuel", Map.of("batches", input.batches())));
            return new FuelOutcome(FuelProvision.none(), true);
        }
        long availableLong = 0;
        for (ResourceKey key : fuelKeys) {
            availableLong += input.fuelStock().availableFor(key);
            if (availableLong > Integer.MAX_VALUE) { availableLong = Integer.MAX_VALUE; break; }
        }
        int availableUnits = (int) availableLong;
        long requiredUnitsLong = baseUnitsLong;
        long creditedLong = 0;
        if (spec.residualAllowed()) {
            long floorTicks = minUnitsLong * burn;
            long creditCap = Math.max(0, requiredBurnLong - floorTicks);
            creditedLong = Math.min(input.fuelStock().confirmedResidualBurnTicks(), creditCap);
            long remainingTicks = Math.max(0, requiredBurnLong - creditedLong);
            long ceilUnits = (remainingTicks + burn - 1L) / burn;
            requiredUnitsLong = Math.min(baseUnitsLong, Math.max(minUnitsLong, ceilUnits));
        }
        int requiredUnits = (int) requiredUnitsLong;
        int credited = (int) Math.min(Integer.MAX_VALUE, creditedLong);
        int deficitUnits = Math.max(0, requiredUnits - availableUnits);
        boolean availableTickShort = (long) availableUnits * burn + creditedLong < requiredBurnLong;
        boolean error = availableUnits < requiredUnits || availableTickShort;
        if (error) {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("requiredUnits", requiredUnits);
            args.put("availableUnits", availableUnits);
            args.put("deficitUnits", deficitUnits);
            args.put("requiredBurnTicks", (int) requiredBurnLong);
            args.put("creditedResidualTicks", credited);
            diagnostics.add(ProbabilityCodes.error(ProbabilityCodes.FUEL_SHORTAGE, "fuel_shortage", stage,
                    "fuel", args));
        }
        return new FuelOutcome(new FuelProvision(fuelKeys, unitsPerBatch, input.batches(), requiredUnits,
                availableUnits, deficitUnits, (int) requiredBurnLong, credited, spec.residualAllowed(), burn), error);
    }
}
