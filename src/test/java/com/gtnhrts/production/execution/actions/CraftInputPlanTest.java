package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.recipe.IngredientSpec.*;
import static org.junit.jupiter.api.Assertions.*;

class CraftInputPlanTest {
    private static final ItemKey A = ItemKey.of("test:copper");
    private static final ItemKey B = ItemKey.of("test:tin");
    private static final ItemKey C = ItemKey.of("test:iron");
    private static final ItemKey RESULT = ItemKey.of("test:device");
    private static final IngredientSpec AB = consumedAny(List.of(A, B), 1, "plate");
    private static final IngredientSpec AC = consumedAny(List.of(A, C), 1, "wire");

    private static RecipeStep recipe(IngredientSpec... grid) {
        return new RecipeStep("craft:device", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(grid), List.of(grid), true, RESULT, 1, List.of());
    }

    @Test void aDisposableSawTravelsFromTheMixedDictionaryToTheGridAsMaterial() {
        var disposable = ItemKey.of("gregtech:gt.ggfab.d1", 7);
        var reusable = ItemKey.of("gregtech:gt.metatool.01", 10);
        var craft = recipe(tool(List.of(reusable, disposable), "saw"), consumed(A, 1));
        var plan = ProductionPlanner.plan(RESULT, 4, true, Map.of(A, 4, disposable, 4), List.of(),
                item -> item.equals(RESULT) ? List.of(craft) : List.of());
        assertTrue(plan.success, plan.summary);
        var stage = plan.stages.get(0);
        assertEquals(Map.of(A, 4, disposable, 4), stage.consumedInputs);
        assertTrue(stage.requiredTools.isEmpty());
        for (int size : new int[]{4, 9}) {
            var wave = CraftInputPlan.create(stage, size).wave(0);
            assertEquals(4, wave.batches());
            assertFalse(wave.pattern()[0].nonConsumed);
            assertEquals(List.of(disposable), wave.pattern()[0].alternatives);
        }
    }

    @Test void genericCircuitCellsReceiveActualStockEvenWhenTheyAreTheOnlyIndexedOption() {
        var hv = consumed(ItemKey.of("dreamcraft:CircuitHV"), 1);
        var processor = new ItemKey("test:processor", 0, "Processor", java.util.Set.of("circuitAdvanced"));
        var step = recipe(hv, hv);
        var plan = ProductionPlanner.plan(RESULT, 1, Map.of(processor, 26), List.of(),
                item -> item.equals(RESULT) ? List.of(step) : List.of());
        assertTrue(plan.success, plan.summary);
        assertEquals(Map.of(processor, 2), plan.stages.get(0).consumedInputs);
        for (int size : new int[]{4, 9}) {
            var wave = CraftInputPlan.create(plan.stages.get(0), size).wave(0);
            assertEquals(List.of(processor), wave.pattern()[0].alternatives);
            assertEquals(List.of(processor), wave.pattern()[1].alternatives);
        }
    }

    @Test void plannedVariantsSurviveTransferFromSearchToGrid() {
        var recipe = recipe(AB, AC);
        var plan = ProductionPlanner.plan(RESULT, 1, true, Map.of(A, 1, B, 1), List.of(),
                item -> item.equals(RESULT) ? List.of(recipe) : List.of());
        assertTrue(plan.success, plan.summary);
        var stage = plan.stages.get(0);
        assertEquals(Map.of(A, 1, B, 1), stage.consumedInputs);
        for (int size : new int[]{4, 9}) {
            var wave = CraftInputPlan.create(stage, size).wave(0);
            assertTrue(wave.choices());
            assertEquals(List.of(B), wave.pattern()[0].alternatives);
            assertEquals(List.of(A), wave.pattern()[1].alternatives);
        }
    }

    @Test void allocationCanMoveMaterialFromAnEarlierFlexibleSlotToANarrowerLaterOne() {
        var inputs = new LinkedHashMap<ItemKey, Integer>();
        inputs.put(A, 2);
        inputs.put(B, 1);
        var stage = new PlannedStage(0, recipe(AB, AC, consumed(A, 1)), null, 1, 1, inputs, List.of());
        var wave = CraftInputPlan.create(stage, 9).wave(0);
        assertEquals(List.of(B), wave.pattern()[0].alternatives);
        assertEquals(List.of(A), wave.pattern()[1].alternatives);
        assertEquals(List.of(A), wave.pattern()[3].alternatives);
        assertNull(wave.pattern()[2]);
    }

    @Test void mixedBatchesStopShiftAtEachVariantBoundaryAndResumeFromReceipts() {
        var inputs = new LinkedHashMap<ItemKey, Integer>();
        inputs.put(A, 3);
        inputs.put(B, 2);
        var stage = new PlannedStage(0, recipe(AB), null, 5, 5, inputs, List.of());
        var plan = CraftInputPlan.create(stage, 4);
        assertEquals(3, plan.wave(0).batches());
        assertEquals(1, plan.wave(2).batches());
        assertEquals(List.of(A), plan.wave(2).pattern()[0].alternatives);
        var resumed = CraftInputPlan.create(stage, 4).wave(3);
        assertEquals(2, resumed.batches());
        assertEquals(List.of(B), resumed.pattern()[0].alternatives);
        assertEquals(0, plan.wave(5).batches());
    }

    @Test void aToolIsNotSelectedFromTheConsumableStock() {
        var file = ItemKey.of("test:file");
        var alt = IngredientSpec.tool(List.of(A, file), "tool");
        var stage = new PlannedStage(0, recipe(alt, AB), null, 1, 1, Map.of(A, 1), List.of(file));
        var wave = CraftInputPlan.create(stage, 4).wave(0);
        assertTrue(wave.pattern()[0].nonConsumed);
        assertEquals(List.of(file), wave.pattern()[0].alternatives);
        assertEquals(List.of(A), wave.pattern()[1].alternatives);
    }

    @Test void inconsistentPlanDoesNotPermitUnplannedSubstitutes() {
        var stage = new PlannedStage(0, recipe(AB, AC), null, 1, 1, Map.of(B, 2), List.of());
        assertNull(CraftInputPlan.create(stage, 4));
    }

    @Test void fixedGridRetainsNativeQuickFill() {
        var stage = new PlannedStage(0, recipe(consumed(A, 1)), null, 5, 5, Map.of(A, 5), List.of());
        var wave = CraftInputPlan.create(stage, 4).wave(0);
        assertFalse(wave.choices());
        assertEquals(5, wave.batches());
    }
}
