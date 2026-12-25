package com.gtnhrts.rts.automation.recipe.other;

import static com.gtnhrts.rts.automation.recipe.other.TinkersSmelteryReadTest.Fixtures;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class NasaWorkbenchReadTest {
    @Test
    void nasaTier1StaticRecipeUsesRowMajorGridLayoutAndFixedBatch() {
        List<ItemKey> cells = new ArrayList<>();
        for (String name : List.of("a", "b", "c", "d", "e")) cells.add(Fixtures.item("test:nasa_" + name));
        ItemKey resultItem = Fixtures.item("test:nasa_result");
        List<OtherRawInput> inputs = new ArrayList<>();
        for (ItemKey cell : cells) inputs.add(Fixtures.consumeItem(cell, 1, 0, 1));
        RecipeConditions conditions = Fixtures.conditions(0, 0, false, -1, List.of(),
                Set.of("nasa.workbench"), false, false);
        Map<String, String> hints = new LinkedHashMap<>();
        hints.put("gridWidth", "3");
        hints.put("gridHeight", "3");
        hints.put("slotToInput", "0,1,-1,2,-1,-1,3,4,-1");
        OtherRawRecipe raw = Fixtures.raw("nasa.workbench", RecipeKind.CUSTOM, inputs,
                List.of(Fixtures.itemOutput(resultItem, 1, 0, OutputRole.PRIMARY)), 0, conditions, null,
                Set.of(), hints, OtherRawRecipe.VERIFIED);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertTrue(recipe.id().canonical().matches("nasa:workbench/[0-9a-f]{16}"));
        assertEquals("nasa.workbench", recipe.sourceId());
        assertEquals("nasa.workbench", recipe.machineGroup());
        assertEquals(RecipeKind.CUSTOM, recipe.kind());
        assertEquals(0, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertFalse(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        assertEquals(Set.of("nasa.workbench"), recipe.conditions().allowedMachineIds());
        assertEquals(5, recipe.inputs().size());
        for (int i = 0; i < 5; i++) {
            Ingredient ingredient = recipe.inputs().get(i);
            assertEquals(List.of(cells.get(i)), ingredient.anyOfItems());
            assertEquals(1, ingredient.count());
            assertEquals(1, ingredient.batchQuantum());
            assertEquals(10_000, ingredient.consumeChanceBp());
            assertEquals(IngredientUse.CONSUME, ingredient.use());
        }
        OutputSpec output = recipe.outputs().get(0);
        assertEquals(resultItem, output.item());
        assertEquals(1, output.count());
        assertEquals(10_000, output.chanceBp());
        assertEquals(OutputRole.PRIMARY, output.role());
        OtherRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals("nasa.workbench", layout.sourceId());
        assertEquals(3, layout.gridWidth());
        assertEquals(3, layout.gridHeight());
        assertEquals(List.of(0, 1, -1, 2, -1, -1, 3, 4, -1), layout.slotToInput());
        assertNull(layout.toolInput());
        assertNull(layout.castInput());
        assertNull(layout.emptyContainer());
        assertNull(layout.filledContainer());
        assertEquals(0, layout.containedFluidMb());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        assertEquals(1, Fixtures.diagnostic(result, "nasa.workbench", "limitations").args().get("count"));
        assertTrue(OtherRecipeLimitations.of("nasa.workbench").stream().anyMatch(l -> l.key().equals("nasa.tier2_plus")));
    }

    @Test
    void nasaTier2LimitationAndDynamicOutputAreExplicitAndNeverFabricated() {
        OtherScanIssue dynamic = OtherRecipeDiagnostics.issue(PlanSeverity.WARN, "non_static_output",
                "nasa.workbench", Map.of("sample", "nasa.dynamic#0"));
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(), Fixtures.allAvailableStatuses(),
                List.of(dynamic)));
        assertTrue(result.catalog().recipes().isEmpty());
        assertEquals(1, result.issues().size());
        assertEquals("rts.automation.recipe.other.diag.non_static_output",
                result.issues().get(0).messageKey());
        PlanDiagnostic dynamicDiag = Fixtures.diagnostic(result, "nasa.workbench", "non_static_output");
        assertEquals("RTS-PLAN-002", dynamicDiag.code());
        assertEquals(PlanSeverity.WARN, dynamicDiag.severity());
        assertEquals(-1, dynamicDiag.stageIndex());
        PlanDiagnostic limitation = Fixtures.diagnostic(result, "nasa.workbench", "limitations");
        assertEquals(PlanSeverity.INFO, limitation.severity());
        assertEquals(1, limitation.args().get("count"));
        List<OtherLimitation> nasaLimits = OtherRecipeLimitations.of("nasa.workbench");
        assertEquals(1, nasaLimits.size());
        assertEquals("nasa.tier2_plus", nasaLimits.get(0).key());
        assertEquals("global", nasaLimits.get(0).scope());
        // Tier-2+ is listed only as limitation; no Tier-2 recipe is published.
        assertTrue(result.layouts().all().isEmpty());
        assertTrue(result.limitations().containsAll(nasaLimits));
    }

    @Test
    void unknownOrInconsistentLayoutHintsFailClosedAsUnverified() {
        ItemKey input = Fixtures.item("test:input");
        ItemKey output = Fixtures.item("test:output");
        RecipeConditions conditions = Fixtures.allowedConditions("nasa.workbench", false, false);
        OtherRawRecipe unknownKey = Fixtures.raw("nasa.workbench", RecipeKind.CUSTOM,
                List.of(Fixtures.consumeItem(input, 1, 0, 1)),
                List.of(Fixtures.itemOutput(output, 1, 0, OutputRole.PRIMARY)), 0, conditions, null,
                Set.of(), Map.of("mystery", "1"), OtherRawRecipe.VERIFIED);
        OtherRawRecipe badGrid = Fixtures.raw("nasa.workbench", RecipeKind.CUSTOM,
                List.of(Fixtures.consumeItem(input, 1, 0, 1)),
                List.of(Fixtures.itemOutput(output, 1, 0, OutputRole.PRIMARY)), 0, conditions, null,
                Set.of(), Map.of("gridWidth", "3", "gridHeight", "3", "slotToInput", "0"), OtherRawRecipe.VERIFIED);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(unknownKey, badGrid)));
        assertTrue(result.catalog().recipes().isEmpty());
        assertEquals(1, result.issues().size());
        OtherScanIssue issue = result.issues().get(0);
        assertEquals("nasa.workbench", issue.sourceId());
        assertEquals(PlanSeverity.WARN, issue.severity());
        assertEquals("rts.automation.recipe.other.diag.unverified", issue.messageKey());
        assertEquals(2, issue.args().get("count"));
        assertEquals("nasa.workbench#0,nasa.workbench#1", issue.args().get("sample"));
        assertEquals("RTS-PLAN-002",
                Fixtures.diagnostic(result, "nasa.workbench", "unverified").code());
    }
}
