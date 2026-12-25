package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.probability.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ToolFuelProvisionTest {
    private static final ItemKey COAL = ItemKey.of("test:coal", 0, "");
    private static final ItemKey OTHER_TOOL = ItemKey.of("test:other_tool", 0, "");

    private static ToolProvision tool(ProbabilityPlan plan, ItemKey key) {
        return plan.tools().stream().filter(t -> t.tool().equals(key)).findFirst().orElseThrow();
    }
    private static Map.Entry<ResourceKey, Integer> fuelAmount(int amount) {
        return ProbabilityExtrasPlanTest.amount(COAL, amount);
    }
    private static ProbabilityInput fuelInput(Recipe recipe, int batches, Map<ResourceKey, Integer> stock, int residual) {
        return ProbabilityExtrasPlanTest.input(recipe, batches, stock, Map.of(), Map.of(), Map.of(), List.of(), Set.of(),
                new FuelStock(stock, residual), false);
    }

    @Test
    void toolDurabilityDeficitUsesConfirmedUsesAndReplacementRouteOrFails008() {
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("tools", List.of(), List.of(), null, 0);
        Map<ItemKey, Integer> uses = new LinkedHashMap<>();
        uses.put(ProbabilityExtrasPlanTest.TOOL, 12);
        uses.put(OTHER_TOOL, 5);
        List<ToolStock> stocks = List.of(new ToolStock(ProbabilityExtrasPlanTest.TOOL, 2, 4),
                new ToolStock(OTHER_TOOL, 1, -1));
        ProbabilityInput denied = ProbabilityExtrasPlanTest.input(recipe, 1, Map.of(), Map.of(), Map.of(), uses,
                stocks, Set.of(ProbabilityExtrasPlanTest.TOOL), FuelStock.empty(), false);
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(denied);
        assertFalse(plan.feasible());
        assertEquals(ProbabilityCodes.TOOL_SHORTAGE, plan.statusCode());
        ToolProvision known = tool(plan, ProbabilityExtrasPlanTest.TOOL);
        assertEquals(12, known.totalUses());
        assertEquals(8, known.availableUses());
        assertEquals(4, known.deficitUses());
        assertTrue(known.replacementRequired());
        assertTrue(known.replacementPlanned());
        ToolProvision unknown = tool(plan, OTHER_TOOL);
        assertEquals(5, unknown.totalUses());
        assertEquals(0, unknown.availableUses(), "remainingUses=-1 is unknown and contributes no confirmed uses");
        assertEquals(5, unknown.deficitUses());
        assertTrue(unknown.replacementRequired());
        assertFalse(unknown.replacementPlanned());
        PlanDiagnostic error = ProbabilityExtrasPlanTest.onlyDiagnostic(plan, ProbabilityCodes.TOOL_SHORTAGE, PlanSeverity.ERROR);
        assertEquals(OTHER_TOOL.canonical(), error.nodeKey());
        assertEquals(2, plan.tools().size());
        assertTrue(plan.flags().contains(StageFlag.TOOL_REPLACEMENT));
        assertTrue(plan.consumed().isEmpty());
        assertTrue(plan.guaranteedOutputs().isEmpty() && plan.chancedOutputs().isEmpty());
        // Both routes available: deficits are planned, not 008; tools still never enter consumed.
        ProbabilityPlan planned = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1, Map.of(),
                Map.of(), Map.of(), uses, stocks, Set.of(ProbabilityExtrasPlanTest.TOOL, OTHER_TOOL),
                FuelStock.empty(), false));
        assertTrue(planned.feasible());
        assertEquals("", planned.statusCode());
        assertTrue(planned.diagnostics().isEmpty());
        assertTrue(tool(planned, OTHER_TOOL).replacementPlanned());
        assertTrue(planned.flags().contains(StageFlag.TOOL_REPLACEMENT));
        assertTrue(planned.consumed().isEmpty());
        assertTrue(planned.tools().stream().allMatch(t -> t.deficitUses() > 0));
        // Record validation / confirmed-use formula.
        assertEquals(8, new ToolStock(ProbabilityExtrasPlanTest.TOOL, 2, 4).confirmedUses());
        assertEquals(0, new ToolStock(ProbabilityExtrasPlanTest.TOOL, 20, -1).confirmedUses());
        assertThrows(IllegalArgumentException.class, () -> new ToolStock(ProbabilityExtrasPlanTest.TOOL, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ToolStock(ProbabilityExtrasPlanTest.TOOL, 1, -2));
    }

    @Test
    void aggregatedToolStockNeedsNoReplacementAndRouteAloneNeverCreatesOne() {
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("tool-enough", List.of(), List.of(), null, 0);
        List<ToolStock> stocks = List.of(new ToolStock(ProbabilityExtrasPlanTest.TOOL, 1, 3),
                new ToolStock(ProbabilityExtrasPlanTest.TOOL, 2, 1));
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1, Map.of(),
                Map.of(), Map.of(), Map.of(ProbabilityExtrasPlanTest.TOOL, 5), stocks,
                Set.of(ProbabilityExtrasPlanTest.TOOL), FuelStock.empty(), false));
        assertTrue(plan.feasible());
        ToolProvision provision = tool(plan, ProbabilityExtrasPlanTest.TOOL);
        assertEquals(5, provision.totalUses());
        assertEquals(3 + 2, provision.availableUses());
        assertEquals(0, provision.deficitUses());
        assertFalse(provision.replacementRequired());
        assertFalse(provision.replacementPlanned());
        assertFalse(plan.flags().contains(StageFlag.TOOL_REPLACEMENT));
        assertTrue(plan.diagnostics().isEmpty());
        assertTrue(plan.tools().size() == 1);
        assertTrue(plan.consumed().isEmpty());
    }

    @Test
    void fuelWorstCaseUsesMinUnitsCeilingAndConfirmedStockNeverCarriesDeficit() {
        FuelSpec noResidual = new FuelSpec(List.of(COAL), List.of(), 2, 10, false);
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("fuel-basic", List.of(), List.of(), noResidual, 25);
        ProbabilityPlan shortPlan = ProbabilityExtrasPlanTest.plan(fuelInput(recipe, 2,
                ProbabilityExtrasPlanTest.stock(fuelAmount(5)), 0));
        assertFalse(shortPlan.feasible());
        assertEquals(ProbabilityCodes.FUEL_SHORTAGE, shortPlan.statusCode());
        FuelProvision fuel = shortPlan.fuel();
        assertEquals(3, fuel.unitsPerBatch());
        assertEquals(2, fuel.batches());
        assertEquals(6, fuel.requiredUnits());
        assertEquals(5, fuel.availableUnits());
        assertEquals(1, fuel.deficitUnits());
        assertEquals(50, fuel.requiredBurnTicks());
        assertEquals(0, fuel.creditedResidualTicks());
        assertFalse(fuel.residualAllowed());
        assertEquals(10, fuel.burnTicksPerUnit());
        assertEquals(List.of(COAL), fuel.fuelKeys());
        assertEquals(PlanSeverity.ERROR, ProbabilityExtrasPlanTest.onlyDiagnostic(shortPlan,
                ProbabilityCodes.FUEL_SHORTAGE, PlanSeverity.ERROR).severity());
        assertTrue(shortPlan.consumed().isEmpty());
        ProbabilityPlan enough = ProbabilityExtrasPlanTest.plan(fuelInput(recipe, 2,
                ProbabilityExtrasPlanTest.stock(fuelAmount(6)), 0));
        assertTrue(enough.feasible());
        assertTrue(enough.diagnostics().isEmpty());
        assertEquals(6, enough.fuel().requiredUnits());
        assertEquals(0, enough.fuel().deficitUnits());
        assertEquals(50, enough.fuel().requiredBurnTicks());
        assertTrue(enough.consumed().isEmpty(), "fuel requiredUnits is merged by P057, not put in material consumed");
        // Explicit fuel==null means no fuel, no default and no diagnostic.
        Recipe noFuel = ProbabilityExtrasPlanTest.recipe("no-fuel", List.of(), List.of(), null, 25);
        ProbabilityPlan none = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(noFuel, 2, Map.of(), Map.of(),
                Map.of(), Map.of(), List.of(), Set.of(), null, false));
        assertTrue(none.feasible());
        assertTrue(none.fuel().fuelKeys().isEmpty());
        assertTrue(none.fuel().isEmpty());
        assertEquals(0, none.fuel().requiredUnits());
        assertTrue(none.diagnostics().isEmpty());
    }

    @Test
    void residualBurnTicksRequireAllowanceConfirmedValueAndMinimumUnitsFloor() {
        FuelSpec residual = new FuelSpec(List.of(COAL), List.of(), 2, 10, true);
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("fuel-residual", List.of(), List.of(), residual, 25);
        FuelStock confirmedResidual = new FuelStock(Map.of(COAL, 2), 10);
        ProbabilityPlan creditedPlan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1,
                ProbabilityExtrasPlanTest.stock(fuelAmount(2)), Map.of(), Map.of(), Map.of(), List.of(), Set.of(),
                confirmedResidual, false));
        assertTrue(creditedPlan.feasible());
        FuelProvision credited = creditedPlan.fuel();
        assertEquals(3, credited.unitsPerBatch());
        assertEquals(2, credited.requiredUnits(), "minimum unitsPerBatch floor remains even with residual ticks");
        assertEquals(2, credited.availableUnits());
        assertEquals(0, credited.deficitUnits());
        assertEquals(25, credited.requiredBurnTicks());
        assertEquals(5, credited.creditedResidualTicks(), "credit is capped by requiredBurn - minUnits*burn");
        assertTrue(credited.residualAllowed());
        // The same confirmed residual is not credited when the spec disallows it.
        FuelSpec forbidden = new FuelSpec(List.of(COAL), List.of(), 2, 10, false);
        Recipe disallowedRecipe = ProbabilityExtrasPlanTest.recipe("fuel-forbidden-residual", List.of(), List.of(), forbidden, 25);
        ProbabilityPlan disallowed = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(disallowedRecipe, 1,
                ProbabilityExtrasPlanTest.stock(fuelAmount(2)), Map.of(), Map.of(), Map.of(), List.of(), Set.of(),
                confirmedResidual, false));
        assertFalse(disallowed.feasible());
        assertEquals(ProbabilityCodes.FUEL_SHORTAGE, disallowed.statusCode());
        assertEquals(0, disallowed.fuel().creditedResidualTicks());
        assertEquals(3, disallowed.fuel().requiredUnits());
        assertEquals(1, disallowed.fuel().deficitUnits());
        // Allowed but zero confirmed residual gives no credit and remains 009.
        ProbabilityPlan unconfirmedResidual = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1,
                ProbabilityExtrasPlanTest.stock(fuelAmount(2)), Map.of(), Map.of(), Map.of(), List.of(), Set.of(),
                new FuelStock(Map.of(COAL, 2), 0), false));
        assertFalse(unconfirmedResidual.feasible());
        assertEquals(ProbabilityCodes.FUEL_SHORTAGE, unconfirmedResidual.statusCode());
        assertEquals(0, unconfirmedResidual.fuel().creditedResidualTicks());
        assertEquals(3, unconfirmedResidual.fuel().requiredUnits());
        // Larger residual is capped so units never fall below minimum; total ticks still exactly cover.
        FuelSpec residualBatch2 = new FuelSpec(List.of(COAL), List.of(), 2, 10, true);
        Recipe wider = ProbabilityExtrasPlanTest.recipe("fuel-residual-cap", List.of(), List.of(), residualBatch2, 40);
        ProbabilityPlan covered = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(wider, 2,
                ProbabilityExtrasPlanTest.stock(fuelAmount(4)), Map.of(), Map.of(), Map.of(), List.of(), Set.of(),
                new FuelStock(Map.of(COAL, 4), 200), false));
        assertTrue(covered.feasible());
        assertEquals(4, covered.fuel().unitsPerBatch());
        assertEquals(4, covered.fuel().requiredUnits());
        assertEquals(40, covered.fuel().creditedResidualTicks());
        assertEquals(80, covered.fuel().requiredBurnTicks());
    }

    @Test
    void fluidFuelUsesItsOwnMbUnitsAndFuelAnyOfSumsByCanonicalAcrossKinds() {
        FuelSpec fluidSpec = new FuelSpec(List.of(), List.of(ProbabilityExtrasPlanTest.OIL), 1, 20, false);
        Recipe fluidRecipe = ProbabilityExtrasPlanTest.recipe("fuel-fluid", List.of(), List.of(), fluidSpec, 30);
        Map<ResourceKey, Integer> oilStock = ProbabilityExtrasPlanTest.stock(
                ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.OIL, 4));
        ProbabilityPlan fluidPlan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(fluidRecipe, 2,
                oilStock, Map.of(), Map.of(), Map.of(), List.of(), Set.of(), new FuelStock(oilStock, 0), false));
        assertTrue(fluidPlan.feasible());
        assertEquals(List.of(ProbabilityExtrasPlanTest.OIL), fluidPlan.fuel().fuelKeys());
        assertEquals(2, fluidPlan.fuel().unitsPerBatch());
        assertEquals(4, fluidPlan.fuel().requiredUnits());
        assertEquals(4, fluidPlan.fuel().availableUnits());
        assertEquals(60, fluidPlan.fuel().requiredBurnTicks());
        assertEquals(20, fluidPlan.fuel().burnTicksPerUnit());
        assertTrue(fluidPlan.consumed().isEmpty());
        // Fuel anyOf follows its explicit canonical-unit aggregation rule even when alternatives
        // mix item and fluid kinds; the same canonical key is never counted twice.
        FuelSpec mixedSpec = new FuelSpec(List.of(COAL), List.of(ProbabilityExtrasPlanTest.OIL), 1, 10, false);
        Recipe mixedRecipe = ProbabilityExtrasPlanTest.recipe("fuel-mixed", List.of(), List.of(), mixedSpec, 10);
        Map<ResourceKey, Integer> mixedStock = ProbabilityExtrasPlanTest.stock(
                ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.OIL, 2));
        ProbabilityPlan mixed = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(mixedRecipe, 2,
                mixedStock, Map.of(), Map.of(), Map.of(), List.of(), Set.of(), new FuelStock(mixedStock, 0), false));
        assertTrue(mixed.feasible());
        assertEquals("", mixed.statusCode());
        assertTrue(mixed.diagnostics().isEmpty());
        assertEquals(2, mixed.fuel().availableUnits());
        assertEquals(2, mixed.fuel().requiredUnits());
        assertEquals(20, mixed.fuel().requiredBurnTicks());
        assertTrue(mixed.fuel().fuelKeys().contains(COAL));
        assertTrue(mixed.fuel().fuelKeys().contains(ProbabilityExtrasPlanTest.OIL));
        Map<ResourceKey, Integer> mixedSplit = ProbabilityExtrasPlanTest.stock(
                ProbabilityExtrasPlanTest.amount(COAL, 1), ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.OIL, 1));
        ProbabilityPlan summed = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(mixedRecipe, 2,
                mixedSplit, Map.of(), Map.of(), Map.of(), List.of(), Set.of(), new FuelStock(mixedSplit, 0), false));
        assertTrue(summed.feasible());
        assertEquals(2, summed.fuel().availableUnits());
        assertEquals(2, summed.fuel().requiredUnits());
        assertTrue(summed.consumed().isEmpty());
        assertTrue(mixed.consumed().isEmpty());
    }

    @Test
    void statusCodePrioritizesErrorsThenWarningsAndRefusesToLet014HideToolFailure() {
        FuelSpec fuelSpec = new FuelSpec(List.of(COAL), List.of(), 1, 1, false);
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("precedence", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 1, 10_000)),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.GOLD, 1, 8_000, OutputRole.PRIMARY)),
                fuelSpec, 1);
        ProbabilityPlan allFailures = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1,
                ProbabilityExtrasPlanTest.stock(), Map.of(),
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 1)),
                Map.of(ProbabilityExtrasPlanTest.TOOL, 1), List.of(), Set.of(), FuelStock.empty(), false));
        assertFalse(allFailures.feasible());
        assertEquals(ProbabilityCodes.UNCONFIRMED_SUPPLY, allFailures.statusCode());
        assertTrue(allFailures.diagnostics().stream().anyMatch(d -> d.code().equals(ProbabilityCodes.TOOL_SHORTAGE)
                && d.severity() == PlanSeverity.ERROR));
        assertTrue(allFailures.diagnostics().stream().anyMatch(d -> d.code().equals(ProbabilityCodes.FUEL_SHORTAGE)
                && d.severity() == PlanSeverity.ERROR));
        assertTrue(allFailures.diagnostics().stream().anyMatch(d -> d.code().equals(ProbabilityCodes.CHANCED_TARGET)
                && d.severity() == PlanSeverity.ERROR));
        assertTrue(allFailures.consumed().isEmpty() && allFailures.guaranteedOutputs().isEmpty()
                && allFailures.chancedOutputs().isEmpty());
        // Removing unconfirmed supply falls back to 007 plus others, and 008 outranks 009/013/007.
        ProbabilityPlan noUnconfirmed = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1,
                ProbabilityExtrasPlanTest.stock(), Map.of(), Map.of(), Map.of(ProbabilityExtrasPlanTest.TOOL, 1),
                List.of(), Set.of(), FuelStock.empty(), false));
        assertFalse(noUnconfirmed.feasible());
        assertEquals(ProbabilityCodes.TOOL_SHORTAGE, noUnconfirmed.statusCode());
        assertTrue(noUnconfirmed.diagnostics().stream().anyMatch(d -> d.code().equals(ProbabilityCodes.MATERIAL_SHORTAGE)
                && d.severity() == PlanSeverity.ERROR));
        assertTrue(noUnconfirmed.diagnostics().stream().noneMatch(d -> d.code().equals(ProbabilityCodes.UNCONFIRMED_SUPPLY)));
        // Fix tool/fuel and allow the chanced target: READY carries WARN 013 only.
        ProbabilityPlan readyWarn = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 1,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 1)),
                Map.of(), Map.of(), Map.of(ProbabilityExtrasPlanTest.TOOL, 1),
                List.of(new ToolStock(ProbabilityExtrasPlanTest.TOOL, 1, 1)),
                Set.of(ProbabilityExtrasPlanTest.TOOL), new FuelStock(Map.of(COAL, 1), 0), true));
        assertTrue(readyWarn.feasible());
        assertEquals("", readyWarn.statusCode(), "WARN-only READY keeps statusCode empty");
        ProbabilityExtrasPlanTest.onlyDiagnostic(readyWarn, ProbabilityCodes.CHANCED_TARGET, PlanSeverity.WARN);
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 1), readyWarn.consumed());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.GOLD, 1), readyWarn.chancedOutputs());
        assertFalse(readyWarn.flags().contains(StageFlag.TOOL_REPLACEMENT));
        assertTrue(readyWarn.consumed().keySet().stream().noneMatch(k -> k.equals(ProbabilityExtrasPlanTest.TOOL) || k.equals(COAL)));
    }
}
