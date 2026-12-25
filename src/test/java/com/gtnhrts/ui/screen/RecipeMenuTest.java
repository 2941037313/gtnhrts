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
        assertTrue(batch.height(150) > batch.height(321));
    }

    @Test void circuitAppearsOnceAndFluidHasExactTooltip() {
        var mix = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "mixer", 2, 7, 20,
                List.of(IngredientSpec.circuit(7), IngredientSpec.consumed(ItemKey.fluid("water"), 1000)),
                List.of(), false, ItemKey.fluid("coolant"), 1250, List.of());
        var row = RecipeMenuRow.of(mix, null);
        assertEquals(2, row.inputs().size());
        assertEquals("#7", row.inputs().get(0).badge());
        assertEquals("1000L", row.inputs().get(1).badge());
        assertEquals("1250L", row.output().badge());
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
