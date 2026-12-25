package com.gtnhrts.rts.automation.recipe.other;

import static com.gtnhrts.rts.automation.recipe.other.TinkersSmelteryReadTest.Fixtures;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class WaterFillReadTest {
    @Test
    void waterFillMapsEmptyContainerToWaterContainerWithoutConsumingWaterFluid() {
        ItemKey emptyBucket = Fixtures.item("test:empty_container");
        ItemKey waterBucket = Fixtures.item("test:water_container");
        RecipeConditions conditions = Fixtures.conditions(0, 0, false, -1, List.of(),
                Set.of("water.source"), false, false);
        Map<String, String> hints = new LinkedHashMap<>();
        hints.put("emptyContainer", emptyBucket.canonical());
        hints.put("filledContainer", waterBucket.canonical());
        hints.put("containedFluidMb", "1000");
        OtherRawRecipe raw = Fixtures.raw("water.fill", RecipeKind.CUSTOM,
                List.of(Fixtures.consumeItem(emptyBucket, 1, 0, 1)),
                List.of(Fixtures.itemOutput(waterBucket, 1, 0, OutputRole.PRIMARY)), 0, conditions, null,
                Set.of(), hints, OtherRawRecipe.VERIFIED);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertTrue(recipe.id().canonical().matches("water:fill/[0-9a-f]{16}"));
        assertEquals("water.fill", recipe.sourceId());
        assertEquals("water.source", recipe.machineGroup());
        assertEquals(RecipeKind.CUSTOM, recipe.kind());
        assertEquals(0, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertFalse(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        assertEquals(0, recipe.conditions().minTier());
        assertEquals(Set.of("water.source"), recipe.conditions().allowedMachineIds());
        assertEquals(1, recipe.inputs().size());
        Ingredient input = recipe.inputs().get(0);
        assertEquals(List.of(emptyBucket), input.anyOfItems());
        assertEquals(List.of(), input.anyOfFluids());
        assertEquals(1, input.count());
        assertEquals(1, input.batchQuantum());
        assertEquals(IngredientUse.CONSUME, input.use());
        assertEquals(10_000, input.consumeChanceBp());
        OutputSpec output = recipe.outputs().get(0);
        assertEquals(waterBucket, output.item());
        assertNull(output.fluid());
        assertEquals(1, output.count());
        assertEquals(10_000, output.chanceBp());
        assertEquals(OutputRole.PRIMARY, output.role());
        OtherRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals("water.fill", layout.sourceId());
        assertEquals(emptyBucket, layout.emptyContainer());
        assertEquals(waterBucket, layout.filledContainer());
        assertEquals(1000, layout.containedFluidMb());
        assertEquals(0, layout.gridWidth());
        assertTrue(layout.slotToInput().isEmpty());
        assertNull(layout.toolInput());
        assertNull(layout.castInput());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        assertEquals(2, Fixtures.diagnostic(result, "water.fill", "limitations").args().get("count"));
        assertEquals(Set.of("water.infinite_source", "water.non_water_container"),
                OtherRecipeLimitations.of("water.fill").stream().map(OtherLimitation::key)
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void nonWaterAndUnregisteredContainerFailuresAreExplicitAndNotFabricated() {
        OtherScanIssue notWater = OtherRecipeDiagnostics.issue(PlanSeverity.WARN, "not_water",
                "water.fill", Map.of("sample", "test:milk_container"));
        OtherScanIssue unregistered = OtherRecipeDiagnostics.issue(PlanSeverity.WARN, "unregistered_container",
                "water.fill", Map.of("sample", "test:mystery_container"));
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(), Fixtures.allAvailableStatuses(),
                List.of(notWater, unregistered)));
        assertTrue(result.catalog().recipes().isEmpty());
        assertEquals(2, result.issues().size());
        Map<String, OtherScanIssue> byKey = new LinkedHashMap<>();
        for (OtherScanIssue issue : result.issues()) byKey.put(issue.messageKey(), issue);
        assertTrue(byKey.containsKey("rts.automation.recipe.other.diag.not_water"));
        assertTrue(byKey.containsKey("rts.automation.recipe.other.diag.unregistered_container"));
        assertEquals("test:milk_container", byKey.get("rts.automation.recipe.other.diag.not_water").args().get("sample"));
        assertEquals("test:mystery_container",
                byKey.get("rts.automation.recipe.other.diag.unregistered_container").args().get("sample"));
        for (String reason : List.of("not_water", "unregistered_container")) {
            PlanDiagnostic diagnostic = Fixtures.diagnostic(result, "water.fill", reason);
            assertEquals("RTS-PLAN-002", diagnostic.code());
            assertEquals(PlanSeverity.WARN, diagnostic.severity());
            assertEquals(-1, diagnostic.stageIndex());
            assertEquals("water.fill", diagnostic.nodeKey());
        }
        assertEquals(2, Fixtures.diagnostic(result, "water.fill", "limitations").args().get("count"));
        assertTrue(result.layouts().all().isEmpty());
        // Missing source status must remain explicit unavailable rather than silently "no recipes".
        OtherSourceStatus unavailable = OtherSourceStatus.unavailable("water.fill",
                OtherSourceTable.find("water.fill").orElseThrow().apiMode(), "provider_unavailable", "unverified");
        OtherRecipeReadResult missing = Fixtures.read(Fixtures.snapshot(List.of(), List.of(unavailable)));
        assertTrue(missing.catalog().recipes().isEmpty());
        assertEquals("provider_unavailable", missing.statuses().get(0).reason());
        assertFalse(missing.statuses().get(0).available());
        assertEquals("rts.automation.recipe.other.diag.provider_unavailable",
                Fixtures.diagnostic(missing, "water.fill", "provider_unavailable").messageKey());
    }
}
