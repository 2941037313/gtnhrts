package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

public final class VanillaCraftingReadTest {
    public static final class Fixtures {
        public static RecipeReadContext ctx(String id) {
            return new RecipeReadContext(id, 3L, 77L, RecipeModelLimits.standard(), VanillaReadLimits.standard());
        }
        public static RecipeReadContext ctx(String id, VanillaReadLimits limits) {
            return new RecipeReadContext(id, 3L, 77L, RecipeModelLimits.standard(), limits);
        }
        public static ItemKey item(String id) { return new ItemKey(id, 0, ""); }
        public static ItemKey item(String id, int meta) { return new ItemKey(id, meta, ""); }
        public static VanillaRecipeReader reader(VanillaRecipeSnapshot snapshot) {
            return new VanillaRecipeReader(c -> snapshot);
        }
        public static RecipeCatalog catalog(VanillaRecipeReadResult result) { return result.catalog(); }
    }

    @Test
    void shapedThreeByThreeWithSpacesAndAlternativesUsesRowMajorInputsAndLayout() {
        ItemKey iron = Fixtures.item("test:iron");
        ItemKey diamond = Fixtures.item("test:diamond");
        ItemKey stick = Fixtures.item("test:stick");
        ItemKey output = Fixtures.item("test:pick");
        List<List<ItemKey>> slots = List.of(
                List.of(iron, diamond, iron), List.of(), List.of(iron, diamond),
                List.of(), List.of(stick), List.of(),
                List.of(), List.of(stick), List.of());
        RawCraftingEntry raw = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 3, 3, slots, output, 2);
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(9L, List.of(raw), List.of(), List.of(),
                List.of(), List.of(), List.of());
        VanillaRecipeReadResult result = Fixtures.reader(snap).readAll(Fixtures.ctx("crafting"));
        RecipeCatalog catalog = result.catalog();
        assertEquals(1, catalog.recipes().size());
        Recipe recipe = catalog.recipes().get(0);
        assertEquals("vanilla.crafting", recipe.sourceId());
        assertEquals(RecipeKind.CRAFTING, recipe.kind());
        assertEquals("crafting.table", recipe.machineGroup());
        assertEquals(0, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertTrue(recipe.flags().isEmpty());
        assertEquals(0, recipe.conditions().minTier());
        assertEquals(-1, recipe.conditions().requiredCircuit());
        assertEquals(1, recipe.outputs().size());
        assertTrue(recipe.id().canonical().matches("vanilla:crafting/shaped/3x3/[0-9a-f]{16}"));
        assertEquals(4, recipe.inputs().size());
        assertEquals(List.of(diamond, iron), recipe.inputs().get(0).anyOfItems());
        assertEquals(1, recipe.inputs().get(0).count());
        assertEquals(IngredientUse.CONSUME, recipe.inputs().get(0).use());
        assertEquals(10_000, recipe.inputs().get(0).consumeChanceBp());
        assertEquals(1, recipe.inputs().get(0).batchQuantum());
        assertEquals(0, recipe.inputs().get(0).toolUsesPerBatch());
        assertEquals(List.of(diamond, iron), recipe.inputs().get(1).anyOfItems());
        assertEquals(List.of(stick), recipe.inputs().get(2).anyOfItems());
        assertEquals(List.of(stick), recipe.inputs().get(3).anyOfItems());
        OutputSpec out = recipe.outputs().get(0);
        assertEquals(output, out.item());
        assertEquals(2, out.count());
        assertEquals(10_000, out.chanceBp());
        assertEquals(OutputRole.PRIMARY, out.role());
        CraftingGridLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals(3, layout.width());
        assertEquals(3, layout.height());
        assertEquals(List.of(0, -1, 1, -1, 2, -1, -1, 3, -1), layout.slotToInput());
        assertEquals(List.of(layout), result.layouts().all());
        assertEquals(Optional.empty(), result.layouts().layoutOf(RecipeId.parse("test:absent")));
        // repeated read from the same registry snapshot is deterministic.
        VanillaRecipeReadResult again = Fixtures.reader(snap).readAll(Fixtures.ctx("crafting"));
        assertEquals(result, again);
        assertTrue(catalog.diagnostics().isEmpty());
    }

    @Test
    void twoByTwoRecipeAndShapelessFourUnitsHaveStableDistinctIds() {
        ItemKey a = Fixtures.item("test:a");
        ItemKey b = Fixtures.item("test:b");
        ItemKey out2 = Fixtures.item("test:out2");
        RawCraftingEntry square = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 2, 2,
                List.of(List.of(a), List.of(b), List.of(b), List.of(a)), out2, 1);
        ItemKey planks = Fixtures.item("test:planks");
        RawCraftingEntry shapeless = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPELESS, 0, 0,
                List.of(List.of(planks), List.of(planks), List.of(planks), List.of(planks)), out2, 4);
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(5L, List.of(square, shapeless), List.of(),
                List.of(), List.of(), List.of(), List.of());
        VanillaRecipeReadResult result = Fixtures.reader(snap).readAll(Fixtures.ctx("crafting"));
        assertEquals(2, result.catalog().recipes().size());
        Recipe shapedRecipe = result.catalog().recipes().stream().filter(r -> r.inputs().size() == 4)
                .findFirst().orElseThrow();
        Recipe shapelessRecipe = result.catalog().recipes().stream().filter(r -> r.inputs().size() == 4
                && r.id().canonical().contains("shapeless")).findFirst().orElseThrow();
        assertTrue(shapedRecipe.id().canonical().matches("vanilla:crafting/shaped/2x2/[0-9a-f]{16}"));
        assertTrue(shapelessRecipe.id().canonical().matches("vanilla:crafting/shapeless/[0-9a-f]{16}"));
        assertNotEquals(shapedRecipe.id(), shapelessRecipe.id());
        assertEquals(4, shapelessRecipe.inputs().size());
        for (Ingredient in : shapelessRecipe.inputs()) {
            assertEquals(List.of(planks), in.anyOfItems());
            assertEquals(1, in.count());
            assertEquals(1, in.batchQuantum());
            assertEquals(IngredientUse.CONSUME, in.use());
        }
        assertEquals(1, result.layouts().all().size());
        assertEquals(shapedRecipe.id(), result.layouts().all().get(0).recipeId());
        assertTrue(result.layouts().layoutOf(shapelessRecipe.id()).isEmpty());
        assertEquals(4, shapelessRecipe.outputs().get(0).count());
    }

    @Test
    void unreadableShapelessSlotAndEmptyShapedGridAreSkippedWithAggregatedDiagnostics() {
        ItemKey a = Fixtures.item("test:a");
        RawCraftingEntry badShapeless = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPELESS, 0, 0,
                List.of(List.of(a), List.of()), Fixtures.item("test:out"), 1);
        RawCraftingEntry emptyShaped = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 2, 2,
                List.of(List.of(), List.of(), List.of(), List.of()), Fixtures.item("test:out"), 1);
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(1L, List.of(badShapeless, emptyShaped), List.of(),
                List.of(), List.of(), List.of(), List.of());
        RecipeCatalog catalog = Fixtures.reader(snap).readAll(Fixtures.ctx("crafting")).catalog();
        assertTrue(catalog.recipes().isEmpty());
        assertEquals(2, catalog.diagnostics().size());
        assertTrue(catalog.diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.vanilla.diag.unreadable_input")));
        assertTrue(catalog.diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.vanilla.diag.invalid_grid")));
        for (var d : catalog.diagnostics()) {
            assertEquals("RTS-PLAN-002", d.code());
            assertEquals(-1, d.stageIndex());
            assertEquals("vanilla.crafting", d.nodeKey());
        }
    }
}
