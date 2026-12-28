package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.widgets.ItemDisplayWidget;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderSheetTest {
    @Test void fluidPresetsUseOneBatchWhileManuallyTypedLitersAndItemCountsAreLiteral() {
        var fluid = ItemKey.fluid("titaniumtetrachloride");
        for (int perBatch : List.of(144, 1000)) {
            var recipe = new RecipeStep("reaction", RecipeStep.Kind.GT_MACHINE, "reactor", 3, -1, 400,
                    List.of(), List.of(), false, fluid, perBatch, List.of());
            var stage = new ProductionPlan.PlannedStage(0, recipe, null, 3, 3 * perBatch, Map.of(), List.of());
            var plan = ProductionPlan.ok(fluid, 3 * perBatch, List.of(stage), Map.of(), Map.of(), null);
            for (int count : List.of(8, 16, 32, 64)) assertEquals(count * perBatch, OrderSheet.presetAmount(fluid, plan, count));
        }
        assertEquals(0, OrderSheet.presetAmount(fluid, null, 16));
        assertEquals(16, OrderSheet.presetAmount(ItemKey.of("test:cable"), null, 16));
        assertEquals(16, QuantityExpression.evaluate("16", 1000000).amount());
    }

    @Test void firstClickSelectsTheAmountAndDigitsReplaceItInsteadOfAppendingToTheDefault() {
        var ui = new LiquidWidgets();
        var amount = ui.registerInput("tree_order_amount", "1", "", 64);
        amount.imeEnabled = false;
        amount.selectAllOnFocus = true;
        amount.visibleThisFrame = true;
        amount.lastW = 180;
        amount.lastH = 30;
        assertTrue(ui.handleMouseClicked(30, 10, 0));
        assertTrue(amount.allSelected);
        for (char letter : "16000".toCharArray()) assertTrue(ui.handleKeyTyped(letter, 0, false, false));
        assertEquals("16000", amount.value);
    }

    @Test void narrowPreviewKeepsTheFullTitleAndTheClockWhenTheBottleneckRowDoesNotFit() {
        var item = ItemKey.of("test:assembly", 0, "Very long assembly name for a narrow review panel");
        var recipe = new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 30,
                List.of(), List.of(), false, item, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 3, 3, Map.of(), List.of());
        var plan = ProductionPlan.ok(item, 3, List.of(stage), Map.of(), Map.of(), null);
        var preview = new OrderSheet.Preview(item, 3, "", plan, false, false, "", null, 0, false);
        var estimate = OrderTiming.summary(plan, plan.timeline(), false);
        assertTrue(estimate.contains(OrderTiming.bottleneck(plan, plan.timeline())));
        for (int height : List.of(274, 456)) {
            var area = new CommanderBounds(0, 0, 284, height);
            var k = mock(CommanderWidgets.class, withSettings().useConstructor(
                    mock(ModularPanel.class, RETURNS_SELF), new LiquidWidgets(), null, area));
            try (var drawing = mockStatic(CommanderWidgets.class)) {
                drawing.when(() -> CommanderWidgets.display(item, null, 32))
                        .thenReturn(mock(ItemDisplayWidget.class, RETURNS_SELF));
                new OrderSheet().build(k, preview, null, mock(OrderSheet.Events.class));
                var rects = ArgumentCaptor.forClass(CommanderBounds.class);
                var paints = ArgumentCaptor.forClass(CommanderWidgets.Paint.class);
                verify(k, atLeastOnce()).paint(rects.capture(), paints.capture());
                var boxes = rects.getAllValues();
                // Paint the clock and output row. The icon has its own R/U hit area beside the title.
                boolean iconHovered = false;
                for (int i = 0; i < boxes.size(); i++) {
                    var box = boxes.get(i);
                    if (box.y() > k.body.y()) continue;
                    paints.getAllValues().get(i).draw(box.w(), box.h(), true);
                    if (box.y() == k.body.y() && box.x() == k.body.x() && box.w() == 32) {
                        assertEquals(item, k.ui.hoveredItem().key());
                        iconHovered = true;
                    }
                }
                assertTrue(iconHovered);
                verify(k).tooltip(estimate);
                verify(k).tooltip(startsWith(item.displayName));
                assertEquals(height > 300, boxes.stream().anyMatch(box -> box.h() == 21));
            }
        }
    }
}
