package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RecipeMenuTest {
    private final ItemKey hammer = ItemKey.of("tool:hammer");
    private final ItemKey stone = ItemKey.of("minecraft:cobblestone");
    private final ItemKey gravel = ItemKey.of("minecraft:gravel");
    private final RecipeStep step = new RecipeStep("gravel", RecipeStep.Kind.CRAFTING_3X3, "crafting", 0, -1, 1,
            List.of(IngredientSpec.tool(List.of(hammer), "hammer"), IngredientSpec.consumed(stone, 1)),
            List.of(), false, gravel, 1, List.of());

    @Test void machineGridDoesNotHideEitherSectionOrOverflowThePreviewAtAnyDensity() {
        for (var density : UiDensity.values()) {
            int pitch = density.station + 8;
            for (int width : new int[]{149, 212, 413}) {
                int columns = Math.max(1, width / pitch);
                for (int height : new int[]{87, 150, 316}) {
                    var both = RecipeChoiceGrid.fit(width, height, pitch, density.slot, columns, columns + 1, 100);
                    assertEquals(columns, both.columns());
                    assertEquals(23 + pitch, both.availableHeight());
                    assertEquals(23 + pitch * 2, both.missingHeight());
                    assertEquals(46 + pitch * 3, both.height());
                    assertTrue(both.detail() + 23 + pitch <= height);
                    assertTrue(both.rows() <= 3);
                    var absent = RecipeChoiceGrid.fit(width, height, pitch, density.slot, 0, 1, 2);
                    assertEquals(0, absent.availableHeight());
                    assertEquals(23 + pitch, absent.height());
                    var available = RecipeChoiceGrid.fit(width, height, pitch, density.slot, 1, 0, 2);
                    assertEquals(0, available.missingHeight());
                    assertEquals(23 + pitch, available.height());
                }
            }
        }
    }

    @Test void singleCraftAndPlannedBatchAreDistinct() {
        var row = RecipeMenuRow.of(step, null);
        assertEquals("◇", row.inputs().get(0).badge());
        assertEquals(stone, row.inputs().get(1).key());
        assertEquals("", row.output().badge());
        var stage = new ProductionPlan.PlannedStage(0, step, null, 9, 9, Map.of(stone, 9), List.of(hammer));
        var batch = RecipeMenuRow.of(step, stage);
        assertEquals("9", batch.inputs().get(0).badge());
        assertEquals(hammer, batch.inputs().get(1).key());
        assertEquals("9", batch.output().badge());
        assertTrue(batch.height(104) > batch.height(321));
    }

    @Test void platePreviewAndAutomaticIronChoiceAgreeWithoutReplacingExplicitMaterials() {
        var ic2 = plate("IC2:itemPlates", 4, "plateIron");
        var gt = plate("gregtech:gt.metaitem.01", 17, "plateIron");
        var wrought = plate("gregtech:gt.metaitem.01", 18, "plateWroughtIron");
        var deadCopper = plate("IC2:itemPlates", 0, "plateCopper");
        var copper = plate("gregtech:gt.metaitem.01", 19, "plateCopper");
        var recipe = new RecipeStep("device", RecipeStep.Kind.CRAFTING_2X2, "crafting", 0, -1, 1,
                List.of(IngredientSpec.consumedAny(List.of(ic2, wrought, gt), 1, "iron"),
                        IngredientSpec.consumedAny(List.of(deadCopper, copper), 1, "copper")),
                List.of(), false, gravel, 1, List.of());
        var row = RecipeMenuRow.of(recipe, null);
        assertEquals(gt, IngredientSpec.consumedAny(List.of(wrought, ic2, gt), 1, "iron").displayAlternative());
        var any = plate("IC2:itemPlates", 1, "plateAnyIron");
        var grade = plate("gregtech:gt.metaitem.01", 18, "plateAnyIron");
        assertEquals(any, IngredientSpec.consumedAny(List.of(any, grade), 1, "any").displayAlternative());
        assertEquals(gt, row.inputs().get(0).key());
        assertEquals(copper, row.inputs().get(1).key());
        var pin = PinnedRecipeSpec.encodeMenuChoice(recipe, null);
        var selected = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, pin);
        assertEquals(List.of(gt), selected.inputs.get(0).alternatives);
        assertEquals(List.of(deadCopper, copper), selected.inputs.get(1).alternatives);
        var manual = PinnedRecipeSpec.encodeWithFocusedInputs(recipe, List.of(
                PinnedRecipeSpec.SlotInput.single(ic2, 1), PinnedRecipeSpec.SlotInput.single(deadCopper, 1)));
        var locked = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, manual);
        assertEquals(ic2, RecipeMenuRow.of(locked, null).inputs().get(0).key());
        assertEquals(deadCopper, RecipeMenuRow.of(locked, null).inputs().get(1).key());
    }

    private static ItemKey plate(String registry, int meta, String ore) {
        return new ItemKey(registry, meta, ore, java.util.Set.of(ore));
    }

    @Test void circuitAppearsOnceAndFluidHasExactTooltip() {
        var mix = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "mixer", 2, 7, 20,
                List.of(IngredientSpec.circuit(7), IngredientSpec.consumed(ItemKey.fluid("water"), 1000)),
                List.of(), false, ItemKey.fluid("coolant"), 1250, List.of());
        var row = RecipeMenuRow.of(mix, null);
        assertEquals(2, row.inputs().size());
        assertEquals("#7", row.inputs().get(0).badge());
        assertEquals("1kL", row.inputs().get(1).badge());
        assertEquals("1.2kL", row.output().badge());
        assertTrue(row.output().tooltip().contains("1250 L"));
    }

    @Test void inventoryHitTestIncludesEmptySlotsAndSeparatesHotbar() {
        for (int size : new int[] {28, 37}) {
            var grid = new TerminalInventoryGrid(14, 35, size);
            for (int cell = 0; cell < 36; cell++) {
                int x = grid.x(cell), y = grid.y(cell);
                int idx = cell < 27 ? cell + 9 : cell - 27;
                assertEquals(idx, grid.at(x, y));
                assertEquals(idx, grid.at(x + size - 3, y + size - 3));
                assertEquals(-1, grid.at(x + size - 1, y));
            }
            assertEquals(-1, grid.at(14, 35 + 3 * size + 4));
            assertEquals(-1, grid.at(13, 35));
        }
    }
}
