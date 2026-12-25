package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.probability.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProbabilityExtrasPlanTest {
    static final ItemKey STONE = ItemKey.of("test:stone", 0, "");
    static final ItemKey IRON = ItemKey.of("test:iron", 0, "");
    static final ItemKey GOLD = ItemKey.of("test:gold", 0, "");
    static final ItemKey DIAMOND = ItemKey.of("test:diamond", 0, "");
    static final ItemKey TOOL = ItemKey.of("test:tool", 0, "");
    static final ItemKey CATALYST = ItemKey.of("test:catalyst", 0, "");
    static final FluidKey WATER = FluidKey.of("test:water", "");
    static final FluidKey OIL = FluidKey.of("test:oil", "");

    static Recipe recipe(String path, List<Ingredient> inputs, List<OutputSpec> outputs, FuelSpec fuel, int duration) {
        return new Recipe(new RecipeId("test:" + path), "test-source", RecipeKind.MACHINE, "test-group", inputs, outputs,
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), fuel, duration, Set.of());
    }
    static OutputSpec itemOut(ItemKey item, int count, int chanceBp, OutputRole role) {
        return new OutputSpec(item, null, count, chanceBp, role);
    }
    static OutputSpec fluidOut(FluidKey fluid, int count, int chanceBp, OutputRole role) {
        return new OutputSpec(null, fluid, count, chanceBp, role);
    }
    static Ingredient consume(ItemKey item, int count, int chanceBp) {
        return new Ingredient(List.of(item), List.of(), count, IngredientUse.CONSUME, chanceBp, 0, 0);
    }
    static Ingredient consume(FluidKey fluid, int count, int chanceBp) {
        return new Ingredient(List.of(), List.of(fluid), count, IngredientUse.CONSUME, chanceBp, 0, 0);
    }
    static Ingredient anyOfConsume(List<ItemKey> items, List<FluidKey> fluids, int count, int chanceBp) {
        return new Ingredient(items, fluids, count, IngredientUse.CONSUME, chanceBp, 0, 0);
    }
    static Ingredient tool(ItemKey item, int usesPerBatch) {
        return new Ingredient(List.of(item), List.of(), 1, IngredientUse.TOOL, 0, 0, usesPerBatch);
    }
    static Ingredient catalyst(ItemKey item) {
        return new Ingredient(List.of(item), List.of(), 1, IngredientUse.CATALYST, 0, 0, 0);
    }
    static Ingredient circuit(ItemKey item) {
        return new Ingredient(List.of(item), List.of(), 0, IngredientUse.CIRCUIT, 0, 0, 0);
    }
    @SafeVarargs
    static Map<ResourceKey, Integer> stock(Map.Entry<? extends ResourceKey, Integer>... entries) {
        LinkedHashMap<ResourceKey, Integer> map = new LinkedHashMap<>();
        for (Map.Entry<? extends ResourceKey, Integer> entry : entries) map.put(entry.getKey(), entry.getValue());
        return map;
    }
    static Map.Entry<ResourceKey, Integer> amount(ResourceKey key, int value) { return Map.entry(key, value); }
    static ProbabilityInput input(Recipe recipe, int batches, Map<ResourceKey, Integer> confirmed) {
        return input(recipe, batches, confirmed, Map.of(), Map.of(), Map.of(), List.of(), Set.of(), FuelStock.empty(), false);
    }
    static ProbabilityInput input(Recipe recipe, int batches, Map<ResourceKey, Integer> confirmed,
            Map<ResourceKey, Integer> committed, Map<ResourceKey, Integer> unconfirmed,
            Map<ItemKey, Integer> toolUses, List<ToolStock> toolStocks, Set<ItemKey> routes, FuelStock fuel,
            boolean allowChancedTarget) {
        return new ProbabilityInput(0, recipe, batches, confirmed, committed, unconfirmed, toolUses, toolStocks,
                routes, fuel, allowChancedTarget);
    }
    static ProbabilityPlan plan(ProbabilityInput input) { return new ProbabilityPlanPass().plan(input); }
    static PlanDiagnostic onlyDiagnostic(ProbabilityPlan plan, String code, PlanSeverity severity) {
        List<PlanDiagnostic> matches = plan.diagnostics().stream()
                .filter(d -> d.code().equals(code) && d.severity() == severity).toList();
        assertEquals(1, matches.size(), "expected one " + code + " " + severity + " in " + plan.diagnostics());
        return matches.get(0);
    }

    @Test
    void guaranteedAndChancedOutputsUseOnlyBasisPointsAndExtrasAreNeverPromised() {
        Recipe recipe = recipe("extras-classify", List.of(), List.of(
                itemOut(STONE, 2, 10_000, OutputRole.PRIMARY),
                itemOut(IRON, 1, 10_000, OutputRole.EXTRA),
                itemOut(GOLD, 1, 9_999, OutputRole.EXTRA),
                fluidOut(WATER, 5, 5_000, OutputRole.EXTRA),
                itemOut(DIAMOND, 1, 0, OutputRole.EXTRA)), null, 20);
        ProbabilityModelChecks.checkNoInputs(recipe);
        assertTrue(ChanceProvisioning.guaranteed(10_000));
        assertFalse(ChanceProvisioning.guaranteed(9_999));
        assertFalse(ChanceProvisioning.guaranteed(0));
        assertThrows(IllegalArgumentException.class, () -> ChanceProvisioning.guaranteed(-1));
        assertThrows(IllegalArgumentException.class, () -> ChanceProvisioning.guaranteed(10_001));
        assertEquals(List.of(recipe.outputs().get(0), recipe.outputs().get(1)), ChanceProvisioning.guaranteed(recipe));
        assertEquals(List.of(recipe.outputs().get(2), recipe.outputs().get(3), recipe.outputs().get(4)),
                ChanceProvisioning.chanced(recipe));
        ProbabilityPlan plan = plan(input(recipe, 3, Map.of()));
        assertTrue(plan.feasible());
        assertEquals("", plan.statusCode());
        assertTrue(plan.consumed().isEmpty());
        assertEquals(2, plan.guaranteedOutputs().size());
        assertEquals(Map.of(STONE, 6, IRON, 3), plan.guaranteedOutputs());
        assertEquals(3, plan.chancedOutputs().size());
        assertEquals(Map.of(GOLD, 3, WATER, 15, DIAMOND, 3), plan.chancedOutputs());
        assertTrue(Collections.disjoint(plan.guaranteedOutputs().keySet(), plan.chancedOutputs().keySet()));
        assertTrue(plan.flags().contains(StageFlag.PROBABILISTIC));
        assertTrue(plan.tools().isEmpty());
        assertTrue(plan.fuel().fuelKeys().isEmpty());
        assertTrue(plan.diagnostics().isEmpty());
        // 10000 bp guaranteed extras are independent of the chanced-target switch.
        Recipe guaranteedExtraOnly = recipe("guaranteed-extra-only", List.of(),
                List.of(itemOut(IRON, 2, 10_000, OutputRole.EXTRA)), null, 0);
        ProbabilityPlan extraPlan = plan(input(guaranteedExtraOnly, 2, Map.of()));
        assertTrue(extraPlan.feasible());
        assertEquals(Map.of(IRON, 4), extraPlan.guaranteedOutputs());
        assertTrue(extraPlan.chancedOutputs().isEmpty());
        assertFalse(extraPlan.flags().contains(StageFlag.PROBABILISTIC));
        assertTrue(extraPlan.diagnostics().isEmpty());
    }

    @Test
    void unconfirmedSupplyIsNeverAvailableAndWarnsOrErrorsInsteadOfMissing007() {
        Recipe recipe = recipe("unconfirmed", List.of(consume(STONE, 1, 10_000)), List.of(), null, 0);
        // Confirmed stock is sufficient; unconfirmed is ignored and produces one WARN 014.
        ProbabilityPlan enough = plan(input(recipe, 2, stock(amount(STONE, 2)), Map.of(),
                stock(amount(STONE, 100)), Map.of(), List.of(), Set.of(), FuelStock.empty(), false));
        assertTrue(enough.feasible());
        assertEquals(Map.of(STONE, 2), enough.consumed());
        onlyDiagnostic(enough, ProbabilityCodes.UNCONFIRMED_SUPPLY, PlanSeverity.WARN);
        assertTrue(enough.diagnostics().stream().noneMatch(d -> d.code().equals(ProbabilityCodes.MATERIAL_SHORTAGE)));
        assertEquals("", enough.statusCode(), "WARN-only diagnostics never fill statusCode");
        // Confirmed stock is short; the unconfirmed key changes the outcome to ERROR 014, never 007.
        ProbabilityPlan needed = plan(input(recipe, 2, stock(amount(STONE, 1)), Map.of(),
                stock(amount(STONE, 1)), Map.of(), List.of(), Set.of(), FuelStock.empty(), false));
        assertFalse(needed.feasible());
        assertEquals(ProbabilityCodes.UNCONFIRMED_SUPPLY, needed.statusCode());
        onlyDiagnostic(needed, ProbabilityCodes.UNCONFIRMED_SUPPLY, PlanSeverity.ERROR);
        assertTrue(needed.diagnostics().stream().noneMatch(d -> d.code().equals(ProbabilityCodes.MATERIAL_SHORTAGE)));
        assertTrue(needed.consumed().isEmpty() && needed.guaranteedOutputs().isEmpty() && needed.chancedOutputs().isEmpty());
        // With no unconfirmed key for the shortage it is a normal 007.
        ProbabilityPlan plainShort = plan(input(recipe, 2, stock(amount(STONE, 1))));
        assertFalse(plainShort.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, plainShort.statusCode());
        onlyDiagnostic(plainShort, ProbabilityCodes.MATERIAL_SHORTAGE, PlanSeverity.ERROR);
        // A probabilistic/future output key cannot pay for the same input even if listed unconfirmed.
        Recipe selfChanced = recipe("self-chanced", List.of(consume(GOLD, 1, 10_000)),
                List.of(itemOut(GOLD, 1, 5_000, OutputRole.EXTRA)), null, 0);
        ProbabilityPlan future = plan(input(selfChanced, 1, Map.of(), Map.of(),
                stock(amount(GOLD, 2)), Map.of(), List.of(), Set.of(), FuelStock.empty(), false));
        assertFalse(future.feasible());
        assertEquals(ProbabilityCodes.UNCONFIRMED_SUPPLY, future.statusCode());
        assertTrue(future.chancedOutputs().isEmpty());
        onlyDiagnostic(future, ProbabilityCodes.UNCONFIRMED_SUPPLY, PlanSeverity.ERROR);
        // Committed stock is subtracted by key; same-unit only, never using another unit as stock.
        ProbabilityPlan committedShort = plan(input(recipe, 2, stock(amount(STONE, 2)),
                stock(amount(STONE, 1)), Map.of(), Map.of(), List.of(), Set.of(), FuelStock.empty(), false));
        assertFalse(committedShort.feasible());
        onlyDiagnostic(committedShort, ProbabilityCodes.MATERIAL_SHORTAGE, PlanSeverity.ERROR);
    }

    @Test
    void warnOnlyStatusIsEmptyAnd007ErrorCanCoexistWith014WarningOr013Warning() {
        Recipe recipe = recipe("warn-coexist", List.of(consume(STONE, 1, 10_000), consume(IRON, 1, 10_000)),
                List.of(), null, 0);
        // STONE is confirmed-coverable but also has positive unconfirmed supply (WARN 014);
        // IRON has confirmed shortage with no unconfirmed overlap (ERROR 007).
        ProbabilityPlan warnAndError = plan(input(recipe, 1,
                stock(amount(STONE, 1)), Map.of(), stock(amount(STONE, 2)), Map.of(), List.of(), Set.of(),
                FuelStock.empty(), false));
        assertFalse(warnAndError.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, warnAndError.statusCode(),
                "ERROR 007 is the status; WARN 014 does not fill statusCode");
        onlyDiagnostic(warnAndError, ProbabilityCodes.UNCONFIRMED_SUPPLY, PlanSeverity.WARN);
        onlyDiagnostic(warnAndError, ProbabilityCodes.MATERIAL_SHORTAGE, PlanSeverity.ERROR);
        assertTrue(warnAndError.diagnostics().stream().noneMatch(d -> d.code().equals(ProbabilityCodes.UNCONFIRMED_SUPPLY)
                && d.severity() == PlanSeverity.ERROR));
        assertTrue(warnAndError.consumed().isEmpty() && warnAndError.guaranteedOutputs().isEmpty()
                && warnAndError.chancedOutputs().isEmpty());
        // With both confirmed stocks sufficient the same WARN 014 stays READY and statusCode is empty.
        ProbabilityPlan warnOnly = plan(input(recipe, 1,
                stock(amount(STONE, 1), amount(IRON, 1)), Map.of(), stock(amount(STONE, 2)), Map.of(), List.of(), Set.of(),
                FuelStock.empty(), false));
        assertTrue(warnOnly.feasible());
        assertEquals("", warnOnly.statusCode());
        onlyDiagnostic(warnOnly, ProbabilityCodes.UNCONFIRMED_SUPPLY, PlanSeverity.WARN);
        assertEquals(Map.of(STONE, 1, IRON, 1), warnOnly.consumed());
        // ERROR 007 plus only WARN 013 also yields statusCode 007.
        Recipe withChancedPrimary = recipe("warn013-error007", List.of(consume(IRON, 1, 10_000)),
                List.of(itemOut(GOLD, 1, 8_000, OutputRole.PRIMARY)), null, 0);
        ProbabilityPlan errorAndWarn = plan(input(withChancedPrimary, 1, Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(), Set.of(), FuelStock.empty(), true));
        assertFalse(errorAndWarn.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, errorAndWarn.statusCode());
        onlyDiagnostic(errorAndWarn, ProbabilityCodes.CHANCED_TARGET, PlanSeverity.WARN);
        onlyDiagnostic(errorAndWarn, ProbabilityCodes.MATERIAL_SHORTAGE, PlanSeverity.ERROR);
    }

    @Test
    void deterministicMapsOrderingAndInputImmutability() {
        Recipe recipe = recipe("determinism", List.of(consume(STONE, 1, 5_000), consume(IRON, 1, 5_000)),
                List.of(itemOut(DIAMOND, 1, 5_000, OutputRole.EXTRA),
                        itemOut(GOLD, 1, 10_000, OutputRole.EXTRA),
                        fluidOut(WATER, 1, 10_000, OutputRole.EXTRA),
                        itemOut(IRON, 1, 10_000, OutputRole.EXTRA)), null, 0);
        LinkedHashMap<ResourceKey, Integer> confirmed = new LinkedHashMap<>();
        confirmed.put(STONE, 3);
        confirmed.put(IRON, 3);
        ProbabilityInput input = input(recipe, 4, confirmed);
        ProbabilityPlan first = plan(input);
        ProbabilityPlan second = plan(input);
        assertEquals(first, second);
        assertEquals(first.statusCode(), second.statusCode());
        List<ResourceKey> consumedOrder = new ArrayList<>(first.consumed().keySet());
        consumedOrder.sort(Comparator.comparing(ResourceKey::canonical));
        assertEquals(consumedOrder, new ArrayList<>(first.consumed().keySet()));
        assertEquals(Map.of(STONE, 3, IRON, 3), first.consumed());
        List<ResourceKey> guaranteedOrder = new ArrayList<>(first.guaranteedOutputs().keySet());
        guaranteedOrder.sort(Comparator.comparing(ResourceKey::canonical));
        assertEquals(guaranteedOrder, new ArrayList<>(first.guaranteedOutputs().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> first.consumed().put(STONE, 0));
        assertThrows(UnsupportedOperationException.class, () -> first.guaranteedOutputs().put(STONE, 0));
        assertThrows(UnsupportedOperationException.class, () -> first.diagnostics().clear());
        assertThrows(UnsupportedOperationException.class, () -> input.confirmedStock().put(STONE, 99));
        confirmed.put(STONE, 99);
        assertEquals(Map.of(STONE, 3, IRON, 3), input.confirmedStock());
        // Reverse stock insertion order still gives equal output/diagnostics.
        LinkedHashMap<ResourceKey, Integer> reversed = new LinkedHashMap<>();
        reversed.put(IRON, 3);
        reversed.put(STONE, 3);
        assertEquals(first, plan(input(recipe, 4, reversed)));
    }

    private static final class ProbabilityModelChecks {
        static void checkNoInputs(Recipe recipe) {
            assertTrue(recipe.inputs().isEmpty());
        }
    }
}
