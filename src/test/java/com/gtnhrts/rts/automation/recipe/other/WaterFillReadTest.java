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

    @Test
    void reflectiveExtractionReadsWaterContainersAndHonoursMissingThreeStates() {
        Fixtures.FakePort port = new Fixtures.FakePort();
        Map<String, Object> filledWater = Fixtures.fakeItem("test:water_bucket", 1);
        Map<String, Object> filledLava = Fixtures.fakeItem("test:lava_bucket", 1);
        Map<String, Object> unreadableFilled = Map.of("unreadable", true);
        Map<String, Object> waterFluid = Fixtures.fakeFluid("water", 1000);
        Map<String, Object> lavaFluid = Fixtures.fakeFluid("lava", 1000);
        Map<Object, Object> registry = new LinkedHashMap<>();
        registry.put(filledWater, waterFluid);
        registry.put(filledLava, lavaFluid);
        registry.put(unreadableFilled, waterFluid);
        port.staticField("net.minecraftforge.fluids.FluidContainerRegistry#fluidContainers", registry);
        port.staticCall("net.minecraftforge.fluids.FluidContainerRegistry#getContainerForFilledItem", args -> {
            if (args[0] == filledWater) return Fixtures.fakeItem("test:empty_bucket", 1);
            if (args[0] == filledLava) return Fixtures.fakeItem("test:empty_lava_bucket", 1);
            return null;
        });
        OtherRecipeReadResult result = new OtherRecipeReader(new McOtherRecipeScanner(port))
                .readSource("water.fill", Fixtures.ctx("water-reflect"));
        OtherSourceStatus status = result.statuses().stream().filter(s -> s.sourceId().equals("water.fill"))
                .findFirst().orElseThrow();
        assertTrue(status.available());
        assertEquals("reflection", status.verification());
        assertEquals(1, result.catalog().recipes().size());
        Recipe recipe = result.catalog().recipes().get(0);
        assertTrue(recipe.id().canonical().matches("water:fill/[0-9a-f]{16}"));
        assertEquals("water.fill", recipe.sourceId());
        assertEquals("water.source", recipe.machineGroup());
        assertEquals(RecipeKind.CUSTOM, recipe.kind());
        assertEquals(Fixtures.item("test:empty_bucket"), recipe.inputs().get(0).anyOfItems().get(0));
        assertEquals(IngredientUse.CONSUME, recipe.inputs().get(0).use());
        assertEquals(List.of(), recipe.inputs().get(0).anyOfFluids());
        assertTrue(recipe.inputs().get(0).anyOfFluids().isEmpty());
        assertEquals(Fixtures.item("test:water_bucket"), recipe.outputs().get(0).item());
        assertEquals(OutputRole.PRIMARY, recipe.outputs().get(0).role());
        OtherRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals(Fixtures.item("test:empty_bucket"), layout.emptyContainer());
        assertEquals(Fixtures.item("test:water_bucket"), layout.filledContainer());
        assertEquals(1000, layout.containedFluidMb());
        assertEquals(2, result.issues().size());
        Map<String, OtherScanIssue> issues = new LinkedHashMap<>();
        for (OtherScanIssue issue : result.issues()) issues.put(issue.messageKey(), issue);
        assertTrue(issues.containsKey("rts.automation.recipe.other.diag.not_water"));
        assertTrue(issues.containsKey("rts.automation.recipe.other.diag.unregistered_container"));
        assertTrue(result.issues().stream().allMatch(i -> i.sourceId().equals("water.fill")
                && i.severity() == PlanSeverity.WARN));
        // Missing class -> provider_unavailable, never an empty "no recipes" source.
        Fixtures.FakePort missingClass = new Fixtures.FakePort()
                .hideClass("net.minecraftforge.fluids.FluidContainerRegistry");
        OtherRecipeReadResult absent = new OtherRecipeReader(new McOtherRecipeScanner(missingClass))
                .readSource("water.fill", Fixtures.ctx("water-absent"));
        assertTrue(absent.catalog().recipes().isEmpty());
        assertFalse(absent.statuses().get(0).available());
        assertEquals("provider_unavailable", absent.statuses().get(0).reason());
        assertEquals("rts.automation.recipe.other.diag.provider_unavailable", absent.issues().get(0).messageKey());
        // Class present but required member missing -> api_mismatch.
        Fixtures.FakePort missingMember = new Fixtures.FakePort()
                .hideMember("net.minecraftforge.fluids.FluidContainerRegistry#getContainerForFilledItem");
        OtherRecipeReadResult mismatch = new OtherRecipeReader(new McOtherRecipeScanner(missingMember))
                .readSource("water.fill", Fixtures.ctx("water-mismatch"));
        assertTrue(mismatch.catalog().recipes().isEmpty());
        assertFalse(mismatch.statuses().get(0).available());
        assertEquals("api_mismatch", mismatch.statuses().get(0).reason());
        assertEquals("rts.automation.recipe.other.diag.api_mismatch", mismatch.issues().get(0).messageKey());
    }
}
