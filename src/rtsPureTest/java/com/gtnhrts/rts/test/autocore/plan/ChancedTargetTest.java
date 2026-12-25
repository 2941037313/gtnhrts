package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.autocore.plan.probability.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ChancedTargetTest {
    private static Recipe targetRecipe(String path) {
        return ProbabilityExtrasPlanTest.recipe(path, List.of(),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.STONE, 2, 8_000, OutputRole.PRIMARY),
                        ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.IRON, 1, 10_000, OutputRole.EXTRA)),
                null, 20);
    }

    @Test
    void allowedChancedTargetIsReadyWithOneWarn013AndUpperBoundChancedOutputOnly() {
        Recipe recipe = targetRecipe("chanced-target-allowed");
        ProbabilityInput input = ProbabilityExtrasPlanTest.input(recipe, 3, Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(), Set.of(), FuelStock.empty(), true);
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(input);
        assertTrue(plan.feasible());
        assertEquals("", plan.statusCode(), "WARN 013 with no ERROR leaves statusCode empty");
        PlanDiagnostic diagnostic = ProbabilityExtrasPlanTest.onlyDiagnostic(plan, ProbabilityCodes.CHANCED_TARGET, PlanSeverity.WARN);
        assertEquals(ProbabilityExtrasPlanTest.STONE.canonical(), diagnostic.nodeKey());
        assertEquals(0, diagnostic.stageIndex());
        assertEquals("rts.automation.plan.probability.diag.chanced_target", diagnostic.messageKey());
        assertTrue(plan.diagnostics().stream().noneMatch(d -> d.severity() == PlanSeverity.ERROR));
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 6), plan.chancedOutputs());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.IRON, 3), plan.guaranteedOutputs());
        assertFalse(plan.guaranteedOutputs().containsKey(ProbabilityExtrasPlanTest.STONE));
        assertFalse(plan.chancedOutputs().containsKey(ProbabilityExtrasPlanTest.IRON));
        assertTrue(plan.flags().contains(StageFlag.PROBABILISTIC));
        assertTrue(plan.consumed().isEmpty());
        ProbabilityPlan repeat = ProbabilityExtrasPlanTest.plan(input);
        assertEquals(plan, repeat);
    }

    @Test
    void disallowedChancedTargetIsError013NotAMaterialShortageOrGuaranteedOutput() {
        Recipe recipe = targetRecipe("chanced-target-disallowed");
        ProbabilityInput input = ProbabilityExtrasPlanTest.input(recipe, 3, Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(), Set.of(), FuelStock.empty(), false);
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(input);
        assertFalse(plan.feasible());
        assertEquals(ProbabilityCodes.CHANCED_TARGET, plan.statusCode());
        PlanDiagnostic diagnostic = ProbabilityExtrasPlanTest.onlyDiagnostic(plan, ProbabilityCodes.CHANCED_TARGET, PlanSeverity.ERROR);
        assertEquals(ProbabilityExtrasPlanTest.STONE.canonical(), diagnostic.nodeKey());
        assertEquals(1, plan.diagnostics().size());
        assertTrue(plan.consumed().isEmpty());
        assertTrue(plan.guaranteedOutputs().isEmpty());
        assertTrue(plan.chancedOutputs().isEmpty());
        assertFalse(plan.guaranteedOutputs().containsKey(ProbabilityExtrasPlanTest.STONE));
        assertTrue(plan.flags().contains(StageFlag.PROBABILISTIC));
        // Even a zero-basis-point PRIMARY remains a chanced target and needs explicit permission.
        Recipe zeroPrimary = ProbabilityExtrasPlanTest.recipe("zero-primary", List.of(),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.STONE, 1, 0, OutputRole.PRIMARY)),
                null, 0);
        ProbabilityPlan zeroDenied = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(zeroPrimary, 1,
                Map.of(), Map.of(), Map.of(), Map.of(), List.of(), Set.of(), FuelStock.empty(), false));
        assertFalse(zeroDenied.feasible());
        assertEquals(ProbabilityCodes.CHANCED_TARGET, zeroDenied.statusCode());
        assertTrue(zeroDenied.consumed().isEmpty() && zeroDenied.guaranteedOutputs().isEmpty()
                && zeroDenied.chancedOutputs().isEmpty());
    }

    @Test
    void chancedTargetUsesWorstConfirmedProvisionAndStillRequiresGuaranteedExtras() {
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("chanced-target-cost", List.of(
                ProbabilityExtrasPlanTest.consume(ProbabilityExtrasPlanTest.STONE, 1, 10_000)),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.GOLD, 2, 8_000, OutputRole.PRIMARY),
                        ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.IRON, 1, 10_000, OutputRole.EXTRA)),
                null, 20);
        Map<com.gtnhrts.rts.api.resource.ResourceKey, Integer> confirmed =
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 4));
        Map<com.gtnhrts.rts.api.resource.ResourceKey, Integer> immutable = Collections.unmodifiableMap(new LinkedHashMap<>(confirmed));
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 3, confirmed, Map.of(),
                Map.of(), Map.of(), List.of(), Set.of(), FuelStock.empty(), true));
        assertTrue(plan.feasible());
        assertEquals("", plan.statusCode(), "WARN 013 with no ERROR leaves statusCode empty");
        ProbabilityExtrasPlanTest.onlyDiagnostic(plan, ProbabilityCodes.CHANCED_TARGET, PlanSeverity.WARN);
        // Whole worst-case step is reserved in consumed (3), not expected 3*0.8 or the surplus 1.
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 3), plan.consumed());
        assertEquals(immutable, confirmed);
        assertEquals(Map.of(ProbabilityExtrasPlanTest.GOLD, 6), plan.chancedOutputs());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.IRON, 3), plan.guaranteedOutputs());
        assertEquals(List.of(ProbabilityExtrasPlanTest.STONE), new ArrayList<>(plan.consumed().keySet()));
        // The target promise never turns guaranteed extras off, and confirmed capacity bounds the plan.
        ProbabilityPlan shortStone = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 3,
                ProbabilityExtrasPlanTest.stock(ProbabilityExtrasPlanTest.amount(ProbabilityExtrasPlanTest.STONE, 2)),
                Map.of(), Map.of(), Map.of(), List.of(), Set.of(), FuelStock.empty(), true));
        assertFalse(shortStone.feasible());
        assertEquals(ProbabilityCodes.MATERIAL_SHORTAGE, shortStone.statusCode());
        assertTrue(shortStone.diagnostics().stream().anyMatch(d -> d.code().equals(ProbabilityCodes.CHANCED_TARGET)
                && d.severity() == PlanSeverity.WARN));
        assertTrue(shortStone.diagnostics().stream().anyMatch(d -> d.code().equals(ProbabilityCodes.MATERIAL_SHORTAGE)
                && d.severity() == PlanSeverity.ERROR));
        assertTrue(shortStone.consumed().isEmpty() && shortStone.guaranteedOutputs().isEmpty()
                && shortStone.chancedOutputs().isEmpty());
    }

    @Test
    void chancedExtraAloneDoesNotTriggerTarget013WhenTargetIsGuaranteed() {
        Recipe recipe = ProbabilityExtrasPlanTest.recipe("chanced-extra-no-target", List.of(),
                List.of(ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.STONE, 1, 10_000, OutputRole.PRIMARY),
                        ProbabilityExtrasPlanTest.itemOut(ProbabilityExtrasPlanTest.DIAMOND, 1, 5_000, OutputRole.EXTRA)),
                null, 0);
        ProbabilityPlan plan = ProbabilityExtrasPlanTest.plan(ProbabilityExtrasPlanTest.input(recipe, 2, Map.of(), Map.of(),
                Map.of(), Map.of(), List.of(), Set.of(), FuelStock.empty(), false));
        assertTrue(plan.feasible());
        assertEquals("", plan.statusCode());
        assertTrue(plan.diagnostics().isEmpty());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.STONE, 2), plan.guaranteedOutputs());
        assertEquals(Map.of(ProbabilityExtrasPlanTest.DIAMOND, 2), plan.chancedOutputs());
        assertTrue(plan.flags().contains(StageFlag.PROBABILISTIC));
    }
}
