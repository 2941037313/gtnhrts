package com.gtnhrts.rts.automation.recipe.other;

import static com.gtnhrts.rts.automation.recipe.other.TinkersSmelteryReadTest.Fixtures;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class GtSpecialMapsReadTest {
    @Test
    void gtCokeOvenAndIndustrialCokeOvenUseSourceSpecificConditionsAndNoFuel() {
        ItemKey coal = Fixtures.item("minecraft:coal");
        ItemKey coke = Fixtures.item("test:coke");
        OtherRawRecipe cokeOven = Fixtures.raw("gt.cokeoven", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(coal, 1, 0, 0)),
                List.of(Fixtures.itemOutput(coke, 1, 0, OutputRole.PRIMARY)), 1000,
                Fixtures.allowedConditions("gt.cokeoven", true, false), null);
        OtherRawRecipe industrial = Fixtures.raw("gt.industrialcokeoven", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(coal, 1, 0, 0)),
                List.of(Fixtures.itemOutput(coke, 1, 0, OutputRole.PRIMARY)), 200,
                Fixtures.conditions(2, 0, false, -1, List.of(), Set.of("gt.industrialcokeoven"), true, true),
                null);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(cokeOven, industrial)));
        assertEquals(2, result.catalog().recipes().size());
        Recipe normal = Fixtures.bySource(result, "gt.cokeoven");
        Recipe power = Fixtures.bySource(result, "gt.industrialcokeoven");
        assertTrue(normal.id().canonical().matches("gt:cokeoven/[0-9a-f]{16}"));
        assertTrue(power.id().canonical().matches("gt:industrialcokeoven/[0-9a-f]{16}"));
        assertNotEquals(normal.id(), power.id());
        assertEquals("gt.cokeoven", normal.machineGroup());
        assertEquals("gt.industrialcokeoven", power.machineGroup());
        assertEquals(RecipeKind.MACHINE, normal.kind());
        assertEquals(RecipeKind.MACHINE, power.kind());
        assertNull(normal.fuel());
        assertNull(power.fuel());
        assertTrue(normal.flags().isEmpty());
        assertTrue(power.flags().isEmpty());
        assertEquals(0, normal.conditions().minTier());
        assertTrue(normal.conditions().requireFormedStructure());
        assertFalse(normal.conditions().requireMaintenance());
        assertEquals(2, power.conditions().minTier());
        assertTrue(power.conditions().requireFormedStructure());
        assertTrue(power.conditions().requireMaintenance());
        assertEquals(Set.of("gt.cokeoven"), normal.conditions().allowedMachineIds());
        assertEquals(Set.of("gt.industrialcokeoven"), power.conditions().allowedMachineIds());
        assertEquals(1000, normal.durationTicks());
        assertEquals(200, power.durationTicks());
        Ingredient input = normal.inputs().get(0);
        assertEquals(List.of(coal), input.anyOfItems());
        assertEquals(1, input.count());
        assertEquals(0, input.batchQuantum());
        assertEquals(10_000, input.consumeChanceBp());
        assertEquals(OutputRole.PRIMARY, normal.outputs().get(0).role());
        assertEquals(10_000, normal.outputs().get(0).chanceBp());
        assertEquals("gt.cokeoven", result.layouts().layoutOf(normal.id()).orElseThrow().sourceId());
        assertEquals("gt.industrialcokeoven", result.layouts().layoutOf(power.id()).orElseThrow().sourceId());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        assertEquals(1, Fixtures.diagnostic(result, "gt.cokeoven", "limitations").args().get("count"));
        assertEquals(1, Fixtures.diagnostic(result, "gt.industrialcokeoven", "limitations").args().get("count"));
        assertTrue(OtherRecipeLimitations.of("gt.cokeoven").stream().anyMatch(l -> l.key().equals("gt.unregistered_special_map")));
    }

    @Test
    void industrialChiselUsesMachineRulesCatalystAndLayoutHintButUnverifiedToolSemanticsSkips() {
        ItemKey tool = Fixtures.item("test:chisel_tool");
        ItemKey input = Fixtures.item("test:block");
        ItemKey output = Fixtures.item("test:chiseled");
        OtherRawRecipe raw = Fixtures.raw("chisel", RecipeKind.MACHINE,
                List.of(Fixtures.catalyst(tool), Fixtures.consumeItem(input, 1, 0, 0)),
                List.of(Fixtures.itemOutput(output, 1, 0, OutputRole.PRIMARY)), 100,
                Fixtures.conditions(1, 0, false, -1, List.of(), Set.of("gt.industrialchisel"), false, false),
                null, Set.of(), Map.of("toolInput", tool.canonical()), OtherRawRecipe.VERIFIED);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertTrue(recipe.id().canonical().matches("chisel:industrial/[0-9a-f]{16}"));
        assertEquals("chisel", recipe.sourceId());
        assertEquals("gt.industrialchisel", recipe.machineGroup());
        assertEquals(1, recipe.conditions().minTier());
        assertFalse(recipe.conditions().requireFormedStructure());
        assertEquals(Set.of("gt.industrialchisel"), recipe.conditions().allowedMachineIds());
        assertEquals(2, recipe.inputs().size());
        Ingredient toolInput = recipe.inputs().get(0);
        assertEquals(IngredientUse.CATALYST, toolInput.use());
        assertEquals(0, toolInput.count());
        assertEquals(0, toolInput.consumeChanceBp());
        assertEquals(0, toolInput.batchQuantum());
        assertEquals(0, toolInput.toolUsesPerBatch());
        assertEquals(List.of(tool), toolInput.anyOfItems());
        assertEquals(0, recipe.inputs().get(1).batchQuantum());
        assertEquals(tool, result.layouts().layoutOf(recipe.id()).orElseThrow().toolInput());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        assertEquals(2, Fixtures.diagnostic(result, "chisel", "limitations").args().get("count"));
        assertEquals(Set.of("chisel.hand", "chisel.tool_durability"),
                OtherRecipeLimitations.of("chisel").stream().map(OtherLimitation::key)
                        .collect(java.util.stream.Collectors.toSet()));
        // Scanner-verified limitation: unverified tool durability is skipped and reported, never guessed.
        OtherScanIssue toolIssue = OtherRecipeDiagnostics.issue(PlanSeverity.WARN,
                "tool_semantics_unverified", "chisel", Map.of("sample", "gt.recipe.industrialchisel#0"));
        OtherRecipeReadResult skipped = Fixtures.read(Fixtures.snapshot(List.of(), Fixtures.allAvailableStatuses(),
                List.of(toolIssue)));
        assertTrue(skipped.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.other.diag.tool_semantics_unverified",
                skipped.issues().get(0).messageKey());
        PlanDiagnostic diagnostic = Fixtures.diagnostic(skipped, "chisel", "tool_semantics_unverified");
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertEquals("RTS-PLAN-002", diagnostic.code());
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals(2, Fixtures.diagnostic(skipped, "chisel", "limitations").args().get("count"));
    }

    @Test
    void cauldronAllowsZeroDurationAndNegativeDurationIsRejected() {
        ItemKey input = Fixtures.item("test:input");
        FluidKey water = Fixtures.fluid("minecraft:water");
        ItemKey output = Fixtures.item("test:washed");
        RecipeConditions conditions = Fixtures.conditions(0, 0, false, -1, List.of(),
                Set.of("cauldron"), false, false);
        OtherRawRecipe zero = Fixtures.raw("cauldron", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(input, 1, 0, 0), Fixtures.consumeFluid(water, 100, 0, 0)),
                List.of(Fixtures.itemOutput(output, 1, 0, OutputRole.PRIMARY)), 0, conditions, null);
        OtherRawRecipe negative = Fixtures.raw("cauldron", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(input, 1, 0, 0)),
                List.of(Fixtures.itemOutput(output, 1, 0, OutputRole.PRIMARY)), -5, conditions, null);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(zero, negative)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertTrue(recipe.id().canonical().matches("cauldron:wash/[0-9a-f]{16}"));
        assertEquals("cauldron", recipe.sourceId());
        assertEquals("cauldron", recipe.machineGroup());
        assertEquals(RecipeKind.MACHINE, recipe.kind());
        assertEquals(0, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertFalse(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        assertEquals(0, recipe.conditions().minTier());
        assertEquals(2, recipe.inputs().size());
        assertEquals(List.of(input), recipe.inputs().get(0).anyOfItems());
        assertEquals(List.of(water), recipe.inputs().get(1).anyOfFluids());
        assertEquals(100, recipe.inputs().get(1).count());
        assertEquals(0, recipe.inputs().get(0).batchQuantum());
        assertEquals(OutputRole.PRIMARY, recipe.outputs().get(0).role());
        assertEquals("cauldron", result.layouts().layoutOf(recipe.id()).orElseThrow().sourceId());
        assertEquals(1, result.issues().size());
        OtherScanIssue issue = result.issues().get(0);
        assertEquals("cauldron", issue.sourceId());
        assertEquals("rts.automation.recipe.other.diag.invalid_duration", issue.messageKey());
        assertEquals("cauldron#1", issue.args().get("sample"));
        PlanDiagnostic diagnostic = Fixtures.diagnostic(result, "cauldron", "invalid_duration");
        assertEquals("RTS-PLAN-002", diagnostic.code());
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals(1, Fixtures.diagnostic(result, "cauldron", "limitations").args().get("count"));
    }

    @Test
    void reflectiveGtSpecialMapExtractionReadsFourMapsThroughTheSamePort() {
        Fixtures.FakePort port = new Fixtures.FakePort();
        Map<String, Object> maps = new LinkedHashMap<>();
        maps.put("gt.recipe.cokeoven", Map.of("mRecipeList", List.of(gtRecipe(
                Fixtures.fakeItem("minecraft:coal", 1), Fixtures.fakeItem("test:coke", 1), 1000, 0L))));
        maps.put("gt.recipe.industrialcokeoven", Map.of("mRecipeList", List.of(gtRecipe(
                Fixtures.fakeItem("minecraft:coal", 1), Fixtures.fakeItem("test:coke", 1), 200, 128L))));
        maps.put("gt.recipe.industrialchisel", Map.of("mRecipeList", List.of(gtRecipe(
                Fixtures.fakeItem("test:block", 1), Fixtures.fakeItem("test:chiseled", 1), 100, 32L))));
        maps.put("gt.recipe.cauldron", Map.of("mRecipeList", List.of(gtRecipe(
                Fixtures.fakeItem("test:dirty", 1), Fixtures.fakeItem("test:clean", 1), 0, 0L))));
        port.staticField("gregtech.api.recipes.RecipeMap#ALL_RECIPE_MAPS", maps);
        OtherRecipeReader reader = new OtherRecipeReader(new McOtherRecipeScanner(port));
        Recipe coke = Fixtures.onlyRecipe(reader.readSource("gt.cokeoven", Fixtures.ctx("gt-fake-coke")));
        assertTrue(coke.id().canonical().matches("gt:cokeoven/[0-9a-f]{16}"));
        assertEquals(0, coke.conditions().minTier());
        assertTrue(coke.conditions().requireFormedStructure());
        assertFalse(coke.conditions().requireMaintenance());
        assertEquals(1000, coke.durationTicks());
        Recipe industrial = Fixtures.onlyRecipe(reader.readSource("gt.industrialcokeoven",
                Fixtures.ctx("gt-fake-industrial")));
        assertTrue(industrial.id().canonical().matches("gt:industrialcokeoven/[0-9a-f]{16}"));
        assertEquals(2, industrial.conditions().minTier());
        assertTrue(industrial.conditions().requireFormedStructure());
        assertTrue(industrial.conditions().requireMaintenance());
        assertEquals(200, industrial.durationTicks());
        Recipe chisel = Fixtures.onlyRecipe(reader.readSource("chisel", Fixtures.ctx("gt-fake-chisel")));
        assertTrue(chisel.id().canonical().matches("chisel:industrial/[0-9a-f]{16}"));
        assertEquals("chisel", chisel.sourceId());
        assertEquals("gt.industrialchisel", chisel.machineGroup());
        assertEquals(1, chisel.conditions().minTier());
        assertFalse(chisel.conditions().requireFormedStructure());
        Recipe cauldron = Fixtures.onlyRecipe(reader.readSource("cauldron", Fixtures.ctx("gt-fake-cauldron")));
        assertTrue(cauldron.id().canonical().matches("cauldron:wash/[0-9a-f]{16}"));
        assertEquals(0, cauldron.durationTicks());
        assertFalse(cauldron.conditions().requireFormedStructure());
        for (Recipe recipe : List.of(coke, industrial, chisel, cauldron)) {
            assertEquals(RecipeKind.MACHINE, recipe.kind());
            assertNull(recipe.fuel());
            assertTrue(recipe.flags().isEmpty());
            assertEquals(0, recipe.inputs().get(0).batchQuantum());
            assertEquals(10_000, recipe.inputs().get(0).consumeChanceBp());
        }
    }

    private static Map<String, Object> gtRecipe(Map<String, Object> inputStack, Map<String, Object> outputStack,
            int duration, long euT) {
        Map<String, Object> recipe = new LinkedHashMap<>();
        recipe.put("mInputs", List.of(inputStack));
        recipe.put("mOutputs", List.of(outputStack));
        recipe.put("mInputChances", new int[]{0});
        recipe.put("mOutputChances", new int[]{0});
        recipe.put("mDuration", duration);
        recipe.put("mEUt", euT);
        return recipe;
    }
}
