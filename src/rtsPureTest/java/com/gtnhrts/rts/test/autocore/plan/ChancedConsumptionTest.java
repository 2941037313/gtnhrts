package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.probability.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ChancedConsumptionTest {
    @Test
    void worstProvisionFormulaCoversChanceZeroFullOneAndCeilingWithoutSkippingExistence() {
        assertEquals(0, ChanceProvisioning.provision(0, 5_000));
        assertEquals(0, ChanceProvisioning.provision(-3, 5_000));
        assertEquals(1, ChanceProvisioning.provision(1, 5_000));
        assertEquals(1, ChanceProvisioning.provision(1, 0));
        assertEquals(1, ChanceProvisioning.provision(3, 0));
        assertEquals(3, ChanceProvisioning.provision(4, 5_000));
        assertEquals(2, ChanceProvisioning.provision(3, 5_000));
        assertEquals(4, ChanceProvisioning.provision(5, 7_500));
        assertEquals(2, ChanceProvisioning.provision(2, 1));
        assertEquals(2, ChanceProvisioning.provision(2, 9_999));
        assertEquals(3, ChanceProvisioning.provision(3, 10_000));
        assertEquals(4, ChanceProvisioning.provision(4, 10_000));
        assertEquals(10_000, ChanceProvisioning.provision(10_000, 10_000));
        assertThrows(IllegalArgumentException.class, () -> ChanceProvisioning.provision(1, -1));
        assertThrows(IllegalArgumentException.class, () -> ChanceProvisioning.provision(1, 10_001));
        // Provision never decreases as batches or chance increases.
        int previous = 0;
        for (int batches = 1; batches <= 12; batches++) {
            int current = ChanceProvisioning.provision(batches, 4_321);
            assertTrue(current >= previous);
            assertTrue(current <= batches);
            previous = current;
        }
    }

    @Test
    void consumedUsesFullWorstProvisionTimesCountAndChargesEachSlotAndKeyOnce() {
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("consumed", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 2, 5_000),
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 3, 5_000),
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.WATER, 2, 5_000)),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.GOLD, 1, 10_000, OutputRole.EXTRA)),
                null, 0);
        // b=4, chance=5000 -> provision=3; stone = 3*2 + 3*3 = 15, fluid = 3*2 = 6.
        ProbabilityInput input = ProbabilityExtrasPlanTest.input(recipe, 4,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 15),
                        ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.WATER, 6)));
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(input);
        assertTrue(plan.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 15, ProbabilityExtrasPlanTest.WATER, 6), plan.consumed());
        assertTrue(plan.flags().contains(StageFlag.PROBABILISTIC));
        assertTrue(plan.diagnostics().isEmpty());
        ProbabilityPlan stoneShort = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 4,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 14),
                        ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.WATER, 6))));
        assertFalse(stoneShort.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, stoneShort.statusCode());
        assertTrue(stoneShort.consumed().isEmpty());
        assertTrue(stoneShort.guaranteedOutputs().isEmpty());
        assertTrue(stoneShort.chancedOutputs().isEmpty());
        assertEquals(PlanSeverity.ERROR, ProbabilityExtrasPlanTest.onlyDiagnostic(stoneShort,
                ProbabilityCodes.MATERIAL_SHORTAGE, PlanSeverity.ERROR).severity());
        // Item count and fluid mB are separate keys/units; fluid short is not masked by extra items.
        ProbabilityPlan fluidShort = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 4,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 15),
                        ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.WATER, 5))));
        assertFalse(fluidShort.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, fluidShort.statusCode());
        assertTrue(fluidShort.consumed().isEmpty());
    }

    @Test
    void fullAndZeroChanceConsumptionKeepExactWorstBounds() {
        Recipe full = ProbabilityExtrasPlanTest.recipe("full-chance", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 2, 10_000)),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.IRON, 1, 10_000, OutputRole.PRIMARY)),
                null, 0);
        ProbabilityPlan fullPlan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(full, 3,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 6))));
        assertTrue(fullPlan.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 6), fullPlan.consumed());
        assertFalse(fullPlan.flags().contains(StageFlag.PROBABILISTIC));
        assertEquals(Map.of(ProbabilityExtrasPlanTest.IRON, 3), fullPlan.guaranteedOutputs());
        ProbabilityPlan fullShort = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(full, 3,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 5))));
        assertFalse(fullShort.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, fullShort.statusCode());
        // chance=0 still requires one existence unit per slot, never zero.
        Recipe zero = ProbabilityExtrasPlanTest.recipe("zero-chance", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 1, 0)),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.IRON, 1, 10_000, OutputRole.PRIMARY)),
                null, 0);
        ProbabilityPlan zeroOk = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(zero, 3,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 1))));
        assertTrue(zeroOk.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 1), zeroOk.consumed());
        assertTrue(zeroOk.diagnostics().isEmpty());
        assertFalse(zeroOk.flags().contains(StageFlag.PROBABILISTIC));
        ProbabilityPlan zeroShort = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(zero, 3, Map.of()));
        assertFalse(zeroShort.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, zeroShort.statusCode());
        // A chance-consumed key alone marks the probabilistic flag (deterministic consumption does not).
        Recipe chanceOnly = ProbabilityExtrasPlanTest.recipe("chance-flag", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 1, 1)),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.IRON, 1, 10_000, OutputRole.PRIMARY)),
                null, 0);
        ProbabilityPlan chancePlan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(chanceOnly, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 2))));
        assertTrue(chancePlan.feasible());
        assertEquals(2, chancePlan.consumed().get(ProbabilityExtrasPlanTest.STONE));
        assertTrue(chancePlan.flags().contains(StageFlag.PROBABILISTIC));
    }

    @Test
    void multiCandidateConsumptionRequiresExplicitSelectionAndNeverUsesLocalStockAllocation() {
        ItemKey tin = ItemKey.of("test:tin", 0, "");
        Recipe alternatives = ProbabilityExtrasPlanTest.recipe("alternatives", List.of(
                ProbabilityExtrasPlanTest.anyOfConsume(List.of(ProbabilityExtrasPlanTest.STONE, tin), List.of(), 2, 10_000)),
                List.of(), null, 0);
        ProbabilityInput ambiguousInput = ProbabilityExtrasPlanTest.input(alternatives, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 2),
                        ProbabilityExtrasPlanTest.amount(tin, 2)));
        // provision=2, count=2 => need=4. With no explicit selection P060 fails closed, never
        // allocates stock-only across alternatives and never guesses from what happens to be in stock.
        ProbabilityPlan ambiguous = ProbabilityExtrasPlanTest.plan(ambiguousInput);
        assertFalse(ambiguous.feasible());
        assertEquals(ProbabilityCodes.UNSUPPORTED, ambiguous.statusCode());
        PlanDiagnostic requiredSelection = ProbabilityExtrasPlanTest.onlyDiagnostic(ambiguous,
                ProbabilityCodes.UNSUPPORTED, PlanSeverity.ERROR);
        assertTrue(requiredSelection.messageKey().endsWith("alternative_selection_required"));
        assertTrue(ambiguous.consumed().isEmpty() && ambiguous.guaranteedOutputs().isEmpty()
                && ambiguous.chancedOutputs().isEmpty());
        // A concrete key selected by P057 is charged alone: 4 STONE, never 2 STONE + 2 tin.
        ProbabilityInput stoneSelected = ProbabilityExtrasPlanTest.input(alternatives, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 4),
                        ProbabilityExtrasPlanTest.amount(tin, 2)));
        ProbabilityPlan stonePlan = new ProbabilityPlanPass().plan(stoneSelected,
                Map.of(0, ProbabilityExtrasPlanTest.STONE));
        assertTrue(stonePlan.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 4), stonePlan.consumed());
        ProbabilityPlan blockedSelection = new ProbabilityPlanPass().plan(ambiguousInput,
                Map.of(0, ProbabilityExtrasPlanTest.STONE));
        assertFalse(blockedSelection.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, blockedSelection.statusCode());
        assertEquals(PlanSeverity.ERROR, ProbabilityExtrasPlanTest.onlyDiagnostic(blockedSelection,
                ProbabilityCodes.MATERIAL_SHORTAGE, PlanSeverity.ERROR).severity());
        // Selecting a key that is not an alternative fails closed with 002.
        ProbabilityPlan invalidSelection = new ProbabilityPlanPass().plan(stoneSelected,
                Map.of(0, ProbabilityExtrasPlanTest.GOLD));
        assertFalse(invalidSelection.feasible());
        assertEquals(ProbabilityCodes.UNSUPPORTED, invalidSelection.statusCode());
        assertTrue(invalidSelection.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith("alternative_selection_invalid")));
        // Duplicate candidates with one unique canonical key need no selection (single candidate).
        Recipe duplicated = ProbabilityExtrasPlanTest.recipe("duplicate-candidates", List.of(
                ProbabilityExtrasPlanTest.anyOfConsume(List.of(ProbabilityExtrasPlanTest.STONE, ProbabilityExtrasPlanTest.STONE),
                        List.of(), 1, 10_000)), List.of(), null, 0);
        ProbabilityPlan uniquePlan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(duplicated, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 2))));
        assertTrue(uniquePlan.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 2), uniquePlan.consumed());
        // Cross-item/fluid alternatives also require a selected concrete key; the chosen unit
        // alone must cover the need (no count + mB sum, no fallback to the other alternative).
        Recipe mixed = ProbabilityExtrasPlanTest.recipe("mixed-unit-input", List.of(
                ProbabilityExtrasPlanTest.anyOfConsume(List.of(ProbabilityExtrasPlanTest.STONE), List.of(ProbabilityExtrasPlanTest.WATER), 1, 10_000)),
                List.of(), null, 0);
        ProbabilityInput mixedInput = ProbabilityExtrasPlanTest.input(mixed, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 1),
                        ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.WATER, 1)));
        assertFalse(ProbabilityExtrasPlanTest.plan(mixedInput).feasible());
        assertFalse(new ProbabilityPlanPass().plan(mixedInput, Map.of(0, ProbabilityExtrasPlanTest.STONE)).feasible());
        assertFalse(new ProbabilityPlanPass().plan(mixedInput, Map.of(0, ProbabilityExtrasPlanTest.WATER)).feasible());
        ProbabilityInput waterSelectedInput = ProbabilityExtrasPlanTest.input(mixed, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.WATER, 2)));
        ProbabilityPlan waterPlan = new ProbabilityPlanPass().plan(waterSelectedInput, Map.of(0, ProbabilityExtrasPlanTest.WATER));
        assertTrue(waterPlan.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.WATER, 2), waterPlan.consumed());
        // Unconfirmed supply is never confirmed even after an explicit selection: selected STONE
        // with only unconfirmed STONE gives 014 ERROR; no selection stays 002 rather than guessing.
        ProbabilityInput unconfirmedInput = ProbabilityExtrasPlanTest.input(alternatives, 2,
                ProbabilityExtrasPlanTest.stock(), Map.of(),
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 10)),
                Map.of(), List.of(), Set.of(), FuelStock.empty(), false);
        assertFalse(ProbabilityExtrasPlanTest.plan(unconfirmedInput).feasible());
        assertEquals(ProbabilityCodes.UNSUPPORTED, ProbabilityExtrasPlanTest.plan(unconfirmedInput).statusCode());
        ProbabilityPlan selectedUnconfirmed = new ProbabilityPlanPass().plan(unconfirmedInput,
                Map.of(0, ProbabilityExtrasPlanTest.STONE));
        assertFalse(selectedUnconfirmed.feasible());
        assertEquals(ProbabilityCodes.UNCONFIRMED_SUPPLY, selectedUnconfirmed.statusCode());
        assertTrue(selectedUnconfirmed.consumed().isEmpty());
    }

    @Test
    void nonConsumedToolsCatalystsAndCircuitsNeverEnterConsumed() {
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("non-consumed", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 1, 10_000),
                ProbabilityExtrasPlanTest.tool(ProbabilityExtrasPlanTest.TOOL, 7),
                ProbabilityExtrasPlanTest.catalyst(ProbabilityExtrasPlanTest.CATALYST),
                ProbabilityExtrasPlanTest.circuit(ItemKey.of("test:circuit", 0, ""))),
                List.of(), null, 0);
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 2,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 2))));
        assertTrue(plan.feasible());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 2), plan.consumed());
        assertTrue(plan.tools().isEmpty(), "toolUses aggregation is P058 input, not inferred from recipe");
        assertTrue(plan.diagnostics().isEmpty());
    }
}
