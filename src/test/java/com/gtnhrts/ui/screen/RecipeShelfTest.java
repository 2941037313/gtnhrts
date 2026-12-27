package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RecipeShelfTest {
    private static final ItemKey PART = ItemKey.of("test:plate");
    private static final ItemKey PRODUCT = ItemKey.of("test:frame");
    private static final RecipeStep PRESS = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "press", 1, -1,
            20, List.of(), List.of(), false, PART, 1, List.of());
    private static final RecipeStep ASSEMBLE = new RecipeStep("craft", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1,
            1, List.of(), List.of(), false, PRODUCT, 1, List.of());

    private static RecipeShelf shelf(int ingredients) {
        var inputs = new LinkedHashMap<ItemKey, Integer>();
        for (int i = 0; i < ingredients; i++) inputs.put(ItemKey.of("test:input_" + i), i + 1);
        var station = WorldStation.gtMachine(new BlockPos3(0, 64, 0), "press", "Press", 1, 11, -1);
        var make = new ProductionPlan.PlannedStage(0, PRESS, station, 4, 4, inputs, List.of());
        var finish = new ProductionPlan.PlannedStage(1, ASSEMBLE, null, 1, 1, Map.of(PART, 4), List.of());
        var plan = ProductionPlan.ok(PRODUCT, 1, List.of(make, finish), inputs, inputs, null);
        return new RecipeShelf(RecipeTreeSummary.from(plan));
    }

    @Test void emptyShelfHasNoScrollRegionOrDivisionByZero() {
        var shelf = shelf(0);
        shelf.groups.clear();
        var area = new CommanderBounds(20, 312, 450, 80);
        shelf.layout(area, 40);
        assertFalse(shelf.wheel(area.cx(), area.cy(), 120));
    }

    @Test void columnsFitTheWindowAtEveryDensityAndHaveIndependentScrollPositions() {
        var shelf = shelf(32);
        assertEquals(List.of(RecipeShelf.Kind.INPUTS, RecipeShelf.Kind.PARTS, RecipeShelf.Kind.OUTPUTS,
                RecipeShelf.Kind.STATIONS), shelf.groups.stream().map(g -> g.kind).toList());
        assertEquals(PART, shelf.groups.get(1).cells.get(0).item());
        assertEquals(4, shelf.groups.get(1).cells.get(0).amount());
        assertEquals(2, shelf.groups.get(3).cells.size());
        assertEquals(PART, shelf.groups.get(3).cells.get(0).item());
        assertEquals(1, shelf.groups.get(3).cells.get(0).use().count());
        for (int pitch : new int[]{36, 40, 44}) {
            for (int width : new int[]{175, 240, 320, 460, 720, 960}) {
                var area = new CommanderBounds(18, 290, width, 82);
                shelf.layout(area, pitch);
                int last = area.x();
                for (var group : shelf.groups) {
                    var box = group.bounds();
                    assertTrue(box.x() >= last);
                    assertTrue(box.right() <= area.right());
                    assertTrue(group.visible() >= 1);
                    assertTrue(group.visible() * pitch <= box.w() || group.visible() == 1);
                    assertTrue(group.first() + group.visible() <= group.cells.size());
                    last = box.right();
                }
                var inputs = shelf.groups.get(0);
                inputs.scroll(-100);
                assertFalse(shelf.wheel(area.x(), area.y() - 1, -120));
                assertTrue(shelf.wheel(inputs.bounds().cx(), inputs.bounds().cy(), -240));
                assertEquals(2, inputs.first());
                assertEquals(0, shelf.groups.get(3).first());
                inputs.scroll(100);
                assertEquals(inputs.cells.size(), inputs.first() + inputs.visible());
            }
        }
        shelf.layout(new CommanderBounds(18, 290, 2000, 82), 36);
        assertEquals(0, shelf.groups.get(0).first());
        assertFalse(shelf.groups.get(0).scrollable());
    }

    @Test void missingItemsComeFirstWithRequiredQuantityAndShortageShownSeparately() {
        var oxygen = ItemKey.fluid("oxygen");
        var water = ItemKey.fluid("water");
        var stock = new RecipeTreeNode(water, 10, 10, 0, null, null, 0, false, false, "", List.of());
        var gap = RecipeTreeNode.missingLeaf(oxygen, 4000, 1000, false, "oxygen");
        var root = new RecipeTreeNode(PRODUCT, 1, 0, 1, ASSEMBLE, null, 1, false, true, "", List.of(stock, gap));
        var plan = ProductionPlan.fail(PRODUCT, 1, Map.of(water, 10, oxygen, 1000),
                List.of(new ProductionPlan.MissingRequirement(oxygen, 3000, "oxygen")), root, "");
        var shelf = new RecipeShelf(RecipeTreeSummary.from(plan));
        assertEquals(3, shelf.groups.size());
        assertEquals(List.of(new RecipeShelf.Cell(oxygen, 4000, 3000, null),
                new RecipeShelf.Cell(water, 10, 0, null)), shelf.groups.get(0).cells);
    }
}
