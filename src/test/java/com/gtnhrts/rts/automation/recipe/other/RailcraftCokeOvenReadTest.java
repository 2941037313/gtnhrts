package com.gtnhrts.rts.automation.recipe.other;

import static com.gtnhrts.rts.automation.recipe.other.TinkersSmelteryReadTest.Fixtures;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RailcraftCokeOvenReadTest {
    @Test
    void railcraftCokeOvenMapsCoalToCokeAndCreosoteWithCookTime() {
        ItemKey coal = Fixtures.item("minecraft:coal");
        ItemKey coke = Fixtures.item("railcraft:coke");
        FluidKey creosote = Fixtures.fluid("railcraft:creosote");
        RecipeConditions conditions = Fixtures.allowedConditions("railcraft.coke_oven", true, false);
        OtherRawRecipe raw = Fixtures.raw("railcraft.coke_oven", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(coal, 1, 0, 1)),
                List.of(Fixtures.itemOutput(coke, 1, 0, OutputRole.PRIMARY),
                        Fixtures.fluidOutput(creosote, 500, 0, OutputRole.EXTRA)),
                1800, conditions, null);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertTrue(recipe.id().canonical().matches("railcraft:coke_oven/[0-9a-f]{16}"));
        assertEquals("railcraft.coke_oven", recipe.sourceId());
        assertEquals(RecipeKind.MACHINE, recipe.kind());
        assertEquals("railcraft.coke_oven", recipe.machineGroup());
        assertEquals(1800, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertTrue(recipe.flags().isEmpty());
        assertTrue(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        assertEquals(Set.of("railcraft.coke_oven"), recipe.conditions().allowedMachineIds());
        Ingredient input = recipe.inputs().get(0);
        assertEquals(List.of(coal), input.anyOfItems());
        assertEquals(1, input.count());
        assertEquals(10_000, input.consumeChanceBp());
        assertEquals(2, recipe.outputs().size());
        OutputSpec primary = recipe.outputs().get(0);
        assertEquals(coke, primary.item());
        assertNull(primary.fluid());
        assertEquals(1, primary.count());
        assertEquals(10_000, primary.chanceBp());
        assertEquals(OutputRole.PRIMARY, primary.role());
        OutputSpec extra = recipe.outputs().get(1);
        assertNull(extra.item());
        assertEquals(creosote, extra.fluid());
        assertEquals(500, extra.count());
        assertEquals(10_000, extra.chanceBp());
        assertEquals(OutputRole.EXTRA, extra.role());
        OtherRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals("railcraft.coke_oven", layout.sourceId());
        assertEquals(0, layout.gridWidth());
        assertTrue(layout.slotToInput().isEmpty());
        assertNull(layout.toolInput());
        assertNull(layout.castInput());
        assertNull(layout.emptyContainer());
        assertNull(layout.filledContainer());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        assertTrue(result.limitations().containsAll(OtherRecipeLimitations.of("railcraft.coke_oven")));
        assertEquals(Set.of("railcraft.full_bucket_fill", "railcraft.canning"),
                OtherRecipeLimitations.of("railcraft.coke_oven").stream().map(OtherLimitation::key)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, Fixtures.diagnostic(result, "railcraft.coke_oven", "limitations").args().get("count"));
        // Never fabricates a direct coke-bucket filling recipe or any recipe beyond the supplied static row.
        assertEquals(1, result.catalog().recipes().size());
        assertTrue(result.catalog().recipes().stream().noneMatch(r -> r.id().canonical().contains("bucket")));
    }

    @Test
    void zeroOrNegativeCookTimeFailsClosedForRailcraftMachineRecipe() {
        ItemKey coal = Fixtures.item("minecraft:coal");
        ItemKey coke = Fixtures.item("railcraft:coke");
        RecipeConditions conditions = Fixtures.allowedConditions("railcraft.coke_oven", true, false);
        for (int duration : new int[]{0, -1}) {
            OtherRawRecipe raw = Fixtures.raw("railcraft.coke_oven", RecipeKind.MACHINE,
                    List.of(Fixtures.consumeItem(coal, 1, 0, 1)),
                    List.of(Fixtures.itemOutput(coke, 1, 0, OutputRole.PRIMARY)),
                    duration, conditions, null);
            OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
            assertTrue(result.catalog().recipes().isEmpty());
            assertEquals(1, result.issues().size());
            assertEquals("railcraft.coke_oven", result.issues().get(0).sourceId());
            assertEquals(PlanSeverity.WARN, result.issues().get(0).severity());
            if (duration == 0) {
                assertEquals("rts.automation.recipe.other.diag.missing_duration",
                        result.issues().get(0).messageKey());
            } else {
                // Negative duration is rejected earlier as invalid_duration.
                assertEquals("rts.automation.recipe.other.diag.invalid_duration",
                        result.issues().get(0).messageKey());
            }
        }
    }

    @Test
    void reflectiveExtractionReadsCokeOvenListAndDegradesOnMissingClassOrMember() {
        Fixtures.FakePort port = new Fixtures.FakePort();
        List<Object> recipes = new ArrayList<>();
        recipes.add(Map.<String, Object>of(
                "getInput", Fixtures.fakeItem("minecraft:coal", 1),
                "getOutput", Fixtures.fakeItem("railcraft:coke", 1),
                "getFluidOutput", Fixtures.fakeFluid("railcraft:creosote", 500),
                "getCookTime", 1800));
        recipes.add(Map.<String, Object>of(
                "getInput", Fixtures.fakeItem("minecraft:coal", 1),
                "getOutput", Fixtures.fakeItem("railcraft:coke", 1),
                "getFluidOutput", Fixtures.fakeFluid("railcraft:creosote", 500),
                "getCookTime", 0));
        Map<String, Object> nullInput = new LinkedHashMap<>();
        nullInput.put("getInput", null);
        nullInput.put("getOutput", Fixtures.fakeItem("railcraft:coke", 1));
        nullInput.put("getFluidOutput", Fixtures.fakeFluid("railcraft:creosote", 500));
        nullInput.put("getCookTime", 100);
        recipes.add(nullInput);
        port.staticField("mods.railcraft.common.util.crafting.RailcraftCraftingManager#cokeOven", recipes);
        OtherRecipeReadResult result = new OtherRecipeReader(new McOtherRecipeScanner(port))
                .readSource("railcraft.coke_oven", Fixtures.ctx("railcraft-reflect"));
        OtherSourceStatus status = result.statuses().stream()
                .filter(s -> s.sourceId().equals("railcraft.coke_oven")).findFirst().orElseThrow();
        assertTrue(status.available());
        assertEquals("reflection", status.verification());
        assertEquals(1, result.catalog().recipes().size());
        Recipe recipe = result.catalog().recipes().get(0);
        assertTrue(recipe.id().canonical().matches("railcraft:coke_oven/[0-9a-f]{16}"));
        assertEquals("railcraft.coke_oven", recipe.sourceId());
        assertEquals(RecipeKind.MACHINE, recipe.kind());
        assertEquals("railcraft.coke_oven", recipe.machineGroup());
        assertEquals(1800, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertTrue(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        assertEquals(Set.of("railcraft.coke_oven"), recipe.conditions().allowedMachineIds());
        assertEquals(Fixtures.item("minecraft:coal"), recipe.inputs().get(0).anyOfItems().get(0));
        assertEquals(Fixtures.item("railcraft:coke"), recipe.outputs().get(0).item());
        assertEquals(OutputRole.PRIMARY, recipe.outputs().get(0).role());
        assertEquals(Fixtures.fluid("railcraft:creosote"), recipe.outputs().get(1).fluid());
        assertEquals(500, recipe.outputs().get(1).count());
        assertEquals(OutputRole.EXTRA, recipe.outputs().get(1).role());
        assertEquals(2, result.issues().size());
        Map<String, OtherScanIssue> issues = new LinkedHashMap<>();
        for (OtherScanIssue issue : result.issues()) issues.put(issue.messageKey(), issue);
        assertEquals("rts.automation.recipe.other.diag.missing_duration",
                issues.get("rts.automation.recipe.other.diag.missing_duration").messageKey());
        assertEquals("cokeOven#1", issues.get("rts.automation.recipe.other.diag.missing_duration").args().get("sample"));
        assertEquals("cokeOven#2", issues.get("rts.automation.recipe.other.diag.unreadable_input").args().get("sample"));
        Fixtures.FakePort missingClass = new Fixtures.FakePort()
                .hideClass("mods.railcraft.common.util.crafting.RailcraftCraftingManager");
        OtherRecipeReadResult absent = new OtherRecipeReader(new McOtherRecipeScanner(missingClass))
                .readSource("railcraft.coke_oven", Fixtures.ctx("railcraft-absent"));
        assertTrue(absent.catalog().recipes().isEmpty());
        assertFalse(absent.statuses().get(0).available());
        assertEquals("provider_unavailable", absent.statuses().get(0).reason());
        Fixtures.FakePort missingMember = new Fixtures.FakePort()
                .hideMember("mods.railcraft.common.util.crafting.RailcraftCraftingManager#cokeOven");
        OtherRecipeReadResult mismatch = new OtherRecipeReader(new McOtherRecipeScanner(missingMember))
                .readSource("railcraft.coke_oven", Fixtures.ctx("railcraft-mismatch"));
        assertTrue(mismatch.catalog().recipes().isEmpty());
        assertFalse(mismatch.statuses().get(0).available());
        assertEquals("api_mismatch", mismatch.statuses().get(0).reason());
    }
}
