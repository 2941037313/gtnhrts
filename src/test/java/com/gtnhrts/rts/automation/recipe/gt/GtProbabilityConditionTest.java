package com.gtnhrts.rts.automation.recipe.gt;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class GtProbabilityConditionTest {
    private static final ItemKey IN = GtRecipeReadTest.Fixtures.item("test:in");
    private static final ItemKey OUT = GtRecipeReadTest.Fixtures.item("test:out");
    private static final ItemKey A = GtRecipeReadTest.Fixtures.item("test:a");
    private static final ItemKey B = GtRecipeReadTest.Fixtures.item("test:b");

    private static GtRecipeReadResult read(String mapKey, GtRawRecipe raw) {
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(1L,
                List.of(new GtMapScan("gt.recipe." + mapKey, List.of(raw))), List.of(),
                GtRecipeReadTest.Fixtures.circuits());
        return GtRecipeReadTest.Fixtures.read(snapshot, "gt-" + mapKey);
    }

    private static GtRawRecipe withSpecial(String key, List<GtRawItemStack> in, List<GtRawSpecialSlot> specials,
            long specialValue, long euT, int duration) {
        return GtRecipeReadTest.Fixtures.full(key, in, List.of(), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(),
                specials, specialValue, euT, duration, true, false, false, false);
    }

    @Test
    void inputChancesMapZeroToGuaranteedAndPositiveVerbatim() {
        GtRawRecipe raw = GtRecipeReadTest.Fixtures.full("chances",
                List.of(GtRecipeReadTest.Fixtures.stack(A, 1), GtRecipeReadTest.Fixtures.stack(B, 1)),
                List.of(0, 2500), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(),
                List.of(), 0L, 32L, 20, true, false, false, false);
        Recipe recipe = read("macerator", raw).catalog().recipes().get(0);
        assertEquals(10_000, recipe.inputs().get(0).consumeChanceBp());
        assertEquals(2500, recipe.inputs().get(1).consumeChanceBp());
        assertEquals(0, recipe.inputs().get(0).batchQuantum());
        assertEquals(0, recipe.inputs().get(1).toolUsesPerBatch());
        assertTrue(recipe.inputs().stream().allMatch(i -> i.use() == IngredientUse.CONSUME));
    }

    @Test
    void outputChancesChooseFirstGuaranteedOtherwiseFirstOverallAndExtrasStayExtra() {
        GtRawRecipe probabilistic = GtRecipeReadTest.Fixtures.full("all-random",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(0),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(A, 1), GtRecipeReadTest.Fixtures.stack(B, 2)),
                List.of(5000, 2000), List.of(), List.of(), List.of(),
                0L, 32L, 30, true, false, false, false);
        Recipe randomRecipe = read("macerator", probabilistic).catalog().recipes().get(0);
        assertEquals(OutputRole.PRIMARY, randomRecipe.outputs().get(0).role());
        assertEquals(5000, randomRecipe.outputs().get(0).chanceBp());
        assertEquals(OutputRole.EXTRA, randomRecipe.outputs().get(1).role());
        assertEquals(2000, randomRecipe.outputs().get(1).chanceBp());
        assertEquals(2, randomRecipe.outputs().get(1).count());
        GtRawRecipe laterGuaranteed = GtRecipeReadTest.Fixtures.full("later-guaranteed",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(0),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(A, 1), GtRecipeReadTest.Fixtures.stack(B, 1)),
                List.of(2000, 0), List.of(), List.of(), List.of(),
                0L, 32L, 30, true, false, false, false);
        Recipe guaranteedRecipe = read("macerator", laterGuaranteed).catalog().recipes().get(0);
        assertEquals(OutputRole.EXTRA, guaranteedRecipe.outputs().get(0).role());
        assertEquals(2000, guaranteedRecipe.outputs().get(0).chanceBp());
        assertEquals(OutputRole.PRIMARY, guaranteedRecipe.outputs().get(1).role());
        assertEquals(10_000, guaranteedRecipe.outputs().get(1).chanceBp());
    }

    @Test
    void invalidInputOutputChancesAndNoInputEmptyOutputMissingDurationAreSkipped() {
        GtRawRecipe badInput = GtRecipeReadTest.Fixtures.full("bad-input",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(-1),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(),
                List.of(), 0L, 32L, 10, true, false, false, false);
        GtRawRecipe badOutput = GtRecipeReadTest.Fixtures.full("bad-output",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(0),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(10_001), List.of(), List.of(),
                List.of(), 0L, 32L, 10, true, false, false, false);
        GtRawRecipe noInput = GtRecipeReadTest.Fixtures.raw("no-input", List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), 32L, 10);
        GtRawRecipe emptyOutput = GtRecipeReadTest.Fixtures.raw("empty-output",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(), 32L, 10);
        GtRawRecipe missingDuration = GtRecipeReadTest.Fixtures.raw("missing-duration",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)),
                32L, 0);
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(6L,
                List.of(new GtMapScan("gt.recipe.macerator",
                        List.of(badInput, badOutput, noInput, emptyOutput, missingDuration))),
                List.of(), GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snapshot, "invalid");
        assertTrue(result.catalog().recipes().isEmpty());
        List<String> keys = result.catalog().diagnostics().stream().map(d -> d.messageKey()).toList();
        assertEquals(4, keys.size());
        assertTrue(keys.contains("rts.automation.recipe.gt.diag.invalid_chance"));
        assertTrue(keys.contains("rts.automation.recipe.gt.diag.no_input"));
        assertTrue(keys.contains("rts.automation.recipe.gt.diag.empty_output"));
        assertTrue(keys.contains("rts.automation.recipe.gt.diag.missing_duration"));
        var invalidChance = result.catalog().diagnostics().stream()
                .filter(d -> d.messageKey().endsWith(".invalid_chance")).findFirst().orElseThrow();
        assertEquals(2, invalidChance.args().get("count"));
    }

    @Test
    void catalystToolAndControllerSpecialSlotsUseRegisteredRulesOnly() {
        List<GtRawSpecialSlot> specials = List.of(
                new GtRawSpecialSlot(List.of(B, A, A)),
                new GtRawSpecialSlot(List.of(B)));
        GtRawRecipe catalyst = withSpecial("forming", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                specials, 0, 32L, 50);
        Recipe catRecipe = read("formingpress", catalyst).catalog().recipes().get(0);
        assertEquals(3, catRecipe.inputs().size());
        Ingredient c1 = catRecipe.inputs().get(1);
        Ingredient c2 = catRecipe.inputs().get(2);
        assertEquals(IngredientUse.CATALYST, c1.use());
        assertEquals(0, c1.count());
        assertEquals(0, c1.consumeChanceBp());
        assertEquals(0, c1.batchQuantum());
        assertEquals(0, c1.toolUsesPerBatch());
        assertEquals(List.of(A, B), c1.anyOfItems());
        assertEquals(List.of(B), c2.anyOfItems());
        assertEquals(OutputRole.PRIMARY, catRecipe.outputs().get(0).role());
        GtRawRecipe tool = withSpecial("tool", List.of(), List.of(
                new GtRawSpecialSlot(List.of(B, A))), 0, 32L, 50);
        GtRecipeReadResult toolResult = read("forgehammer", tool);
        Recipe toolRecipe = toolResult.catalog().recipes().get(0);
        assertEquals(1, toolRecipe.inputs().size());
        Ingredient t = toolRecipe.inputs().get(0);
        assertEquals(IngredientUse.TOOL, t.use());
        assertEquals(0, t.count());
        assertEquals(0, t.consumeChanceBp());
        assertEquals(0, t.batchQuantum());
        assertEquals(1, t.toolUsesPerBatch());
        assertEquals(List.of(A, B), t.anyOfItems());
        assertEquals(GtSpecialSlotRule.TOOL_USE,
                toolResult.layouts().layoutOf(toolRecipe.id()).orElseThrow().specialSlot());
        GtRawRecipe controller = withSpecial("controller", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(new GtRawSpecialSlot(List.of(B, A))), 0, 32L, 50);
        GtRecipeReadResult calResult = read("cal", controller);
        Recipe cal = calResult.catalog().recipes().get(0);
        assertEquals(1, cal.inputs().size());
        assertEquals(IngredientUse.CONSUME, cal.inputs().get(0).use());
        assertEquals(Set.of("gt.cal"), cal.conditions().allowedMachineIds());
        GtRecipeLayout calLayout = calResult.layouts().layoutOf(cal.id()).orElseThrow();
        assertEquals(List.of(A, B), calLayout.controllerSlot());
        assertEquals(GtSpecialSlotRule.CONTROLLER_SLOT, calLayout.specialSlot());
        GtRawRecipe controllerOnly = withSpecial("controller-only", List.of(),
                List.of(new GtRawSpecialSlot(List.of(A))), 0, 32L, 50);
        GtRecipeReadResult only = read("cal", controllerOnly);
        assertTrue(only.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.no_input", only.issues().get(0).messageKey());
        GtRawRecipe unregistered = withSpecial("unknown", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(new GtRawSpecialSlot(List.of(A))), 0, 32L, 50);
        GtRecipeReadResult unregisteredResult = read("mystery", unregistered);
        assertTrue(unregisteredResult.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.special_slot_unverified",
                unregisteredResult.issues().get(0).messageKey());
    }

    @Test
    void conditionsUseHeatCleanroomMultiblockFlagsAndRejectUnregisteredSpecialValues() {
        GtRawRecipe ebf = withSpecial("ebf", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), 1800L, 128L, 300);
        Recipe ebfRecipe = read("blastfurnace", ebf).catalog().recipes().get(0);
        assertEquals(1800, ebfRecipe.conditions().requiredHeatK());
        assertEquals(2, ebfRecipe.conditions().minTier());
        assertTrue(ebfRecipe.conditions().requireFormedStructure());
        assertTrue(ebfRecipe.conditions().requireMaintenance());
        assertFalse(ebfRecipe.conditions().cleanroom());
        assertEquals(Set.of("gt.blastfurnace"), ebfRecipe.conditions().allowedMachineIds());
        GtRawRecipe clean = withSpecial("clean", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), 0L, 32L, 30);
        Recipe cleanRecipe = read("circuitassembler", clean).catalog().recipes().get(0);
        assertEquals(1, cleanRecipe.conditions().minTier());
        assertTrue(cleanRecipe.conditions().cleanroom());
        assertFalse(cleanRecipe.conditions().requireFormedStructure());
        assertFalse(cleanRecipe.conditions().requireMaintenance());
        GtRawRecipe badValue = withSpecial("bad-value", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), 42L, 32L, 30);
        GtRecipeReadResult bad = read("mystery", badValue);
        assertTrue(bad.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.special_value_unverified", bad.issues().get(0).messageKey());
        GtRawRecipe unknownMap = withSpecial("default", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), 0L, 2048L, 30);
        Recipe defaultRecipe = read("mystery", unknownMap).catalog().recipes().get(0);
        assertEquals("gt.mystery", defaultRecipe.machineGroup());
        assertEquals(Set.of("gt.mystery"), defaultRecipe.conditions().allowedMachineIds());
        assertEquals(4, defaultRecipe.conditions().minTier());
        assertFalse(defaultRecipe.conditions().requireFormedStructure());
    }
}
