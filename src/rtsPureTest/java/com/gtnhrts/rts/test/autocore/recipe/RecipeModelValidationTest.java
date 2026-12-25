package com.gtnhrts.rts.test.autocore.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RecipeModelValidationTest {
    @Test
    void limitsAndMalformedEmptyShapesReturnDiagnosticsWithoutMutation() {
        Recipe base = RecipeCatalogModelTest.Fixtures.recipe("test:rules");
        RecipeModelLimits tiny = new RecipeModelLimits(1, 1, 1, 1, 1, 8);
        Recipe tooManyOutputs = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), List.of(RecipeCatalogModelTest.Fixtures.primary(ItemKey.of("test:a", 0, "")),
                        new OutputSpec(null, FluidKey.of("test:f", ""), 1, 100, OutputRole.EXTRA)),
                base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult result = RecipeModelNormalizer.normalize(tooManyOutputs, tiny);
        assertFalse(result.accepted());
        assertNull(result.recipe());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-002")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.model.diag.outputs_limit")));
        Recipe tooManyAlts = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                List.of(new Ingredient(List.of(ItemKey.of("test:a", 0, ""), ItemKey.of("test:b", 0, "")),
                        List.of(), 1, IngredientUse.CONSUME, 0, 0, 0)),
                base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult alts = RecipeModelNormalizer.normalize(tooManyAlts, tiny);
        assertFalse(alts.accepted());
        assertTrue(alts.diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.model.diag.ingredient_alternatives_limit")));
        Recipe tooManyIds = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of("test:a", "test:b"), false, false),
                base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult ids = RecipeModelNormalizer.normalize(tooManyIds, tiny);
        assertFalse(ids.accepted());
        assertTrue(ids.diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.model.diag.machine_ids_invalid")));
        Recipe longId = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        RecipeModelLimits stringTiny = new RecipeModelLimits(10, 16, 16, 64, 64, 3);
        RecipeModelResult strings = RecipeModelNormalizer.normalize(longId, stringTiny);
        assertFalse(strings.accepted());
        assertTrue(strings.diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.model.diag.source_invalid")));
        assertFalse(RecipeModelLimits.standard().maxStringChars() < 1);
        assertThrows(IllegalArgumentException.class, () -> new RecipeModelLimits(0, 1, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new RecipeModelLimits(1, 0, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> RecipeModelNormalizer.normalize(base, null));
    }

    @Test
    void apiConstructorsGuardHardShapeAndNormalizerRevalidatesToolRules() {
        assertThrows(IllegalArgumentException.class, () -> new OutputSpec(null, null, 1, 100, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class, () -> new OutputSpec(ItemKey.of("test:a", 0, ""), null,
                1, -1, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(), List.of(), 1,
                IngredientUse.CONSUME, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 0, IngredientUse.CONSUME, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 0, IngredientUse.CONSUME, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 1, IngredientUse.CONSUME, 10_001, 0, 0));
        Recipe base = RecipeCatalogModelTest.Fixtures.recipe("test:revalidate");
        Ingredient toolNoUses = new Ingredient(List.of(ItemKey.of("test:tool", 0, "")), List.of(), 1,
                IngredientUse.TOOL, 0, 0, 0);
        Recipe tool = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(), List.of(toolNoUses),
                base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult rejected = RecipeModelNormalizer.normalize(tool, RecipeModelLimits.standard());
        assertFalse(rejected.accepted());
        assertTrue(rejected.diagnostics().stream().allMatch(d -> d.code().equals("RTS-PLAN-002")
                && d.stageIndex() == -1));
        assertThrows(IllegalArgumentException.class, () -> new RecipeConditions(0, 0, false, -1,
                List.of(), Set.of(""), false, false));
        assertThrows(IllegalArgumentException.class, () -> new RecipeConditions(-1, 0, false, -1,
                List.of(), Set.of(), false, false));
        assertThrows(IllegalArgumentException.class, () -> new RecipeConditions(0, 0, false, -2,
                List.of(), Set.of(), false, false));
    }

    @Test
    void quantumAndValidToolCatalystFuelRulesAreAcceptedOrRejectedAsSpecified() {
        Recipe base = RecipeCatalogModelTest.Fixtures.recipe("test:quantum");
        Ingredient validQuantum = new Ingredient(List.of(ItemKey.of("test:a", 0, "")), List.of(), 10,
                IngredientUse.CONSUME, 0, 5, 0);
        Ingredient derivedQuantum = new Ingredient(List.of(ItemKey.of("test:a", 0, "")), List.of(), 7,
                IngredientUse.CONSUME, 0, 0, 0);
        Ingredient catalyst = new Ingredient(List.of(ItemKey.of("test:c", 0, "")), List.of(), 0,
                IngredientUse.CATALYST, 0, 0, 0);
        Ingredient tool = new Ingredient(List.of(ItemKey.of("test:t", 0, "")), List.of(), 1,
                IngredientUse.TOOL, 0, 0, 24);
        Recipe valid = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                List.of(validQuantum, derivedQuantum, catalyst, tool), base.outputs(), base.conditions(),
                base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult accepted = RecipeModelNormalizer.normalize(valid, RecipeModelLimits.standard());
        assertTrue(accepted.accepted());
        assertEquals(4, accepted.recipe().inputs().size());
        assertEquals(5, accepted.recipe().inputs().get(0).batchQuantum());
        assertEquals(0, accepted.recipe().inputs().get(1).batchQuantum());
        assertEquals(24, accepted.recipe().inputs().get(3).toolUsesPerBatch());
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 7, IngredientUse.CONSUME, 0, 5, 0));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 0, IngredientUse.CONSUME, 0, 5, 0));
        Recipe noFuel = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(), base.conditions(), null, base.durationTicks(), base.flags());
        assertTrue(RecipeModelNormalizer.normalize(noFuel, RecipeModelLimits.standard()).accepted());
        assertThrows(IllegalArgumentException.class, () -> new FuelSpec(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 1, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new FuelSpec(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 0, 200, false));
        PlanDiagnostic diag = RecipeModelDiagnostics.diagnostic("RTS-PLAN-010", PlanSeverity.WARN,
                "ingredient_quantum", "test:q", Map.of("count", 7, "batchQuantum", 5));
        assertEquals(-1, diag.stageIndex());
        assertEquals("RTS-PLAN-010", diag.code());
        assertThrows(IllegalArgumentException.class, () -> RecipeModelDiagnostics.diagnostic("RTS-PLAN-999",
                PlanSeverity.WARN, "x", "n", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> RecipeModelDiagnostics.invalid("x", "n",
                Map.of("bad", new Object())));
    }
}
