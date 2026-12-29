package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import com.gtnhrts.ui.planner.RtsTreeLayout;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.isNull;

/** Use the real canvas, viewport and hit dispatcher. Only the GPU and live game lookups are stubbed. */
class RecipeTreeCanvasTest {
    private static final ItemKey PLATE = ItemKey.of("test:plate", 0, "Plate");
    private static final ItemKey DEVICE = ItemKey.of("test:device", 0, "Device");
    private static final ItemKey INGOT = ItemKey.of("test:ingot", 0, "Ingot");

    @Test void aMachineTooSmallToDrawLeavesBlankSpaceForDragging() {
        var recipe = new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(), List.of(), false, DEVICE, 1, List.of());
        var root = new RecipeTreeNode(DEVICE, 1, 0, 1, recipe, null, 1, false, false, "",
                List.of(RecipeTreeNode.fromStock(INGOT, 1, false)));
        var plan = ProductionPlan.ok(DEVICE, 1, List.of(), Map.of(INGOT, 1), Map.of(INGOT, 1), root);
        var row = new ProductionQueue.QueueEntry(DEVICE, null, 1);
        var ui = new LiquidWidgets();
        var canvas = new RecipeTreeCanvas(ui, item -> null);
        var tree = RtsTreeLayout.layout(root, Set.of(), false, UiDensity.current().station);
        var view = new RtsTreeLayout.Viewport();
        view.fit(tree, 284, 50);
        var node = tree.nodes.get(0);
        int mx = view.screenX(node.processX()), my = view.screenY(node.processY());
        assertTrue(mx < view.screenX(node.x));
        assertTrue(view.screenX(node.processX() + node.processRadius()) - view.screenX(node.visualLeft()) < 6);
        var chosen = new AtomicReference<RecipeTreeNode>();
        var palette = RtsTheme.resolvedPalette();
        try (var skin = Mockito.mockStatic(CommanderSkin.class);
             var renderer = Mockito.mockStatic(LiquidGlassRenderer.class);
             var icons = Mockito.mockStatic(RtsIcons.class);
             var fonts = Mockito.mockStatic(RtsTrueTypeFont.class)) {
            var font = Mockito.mock(RtsTrueTypeFont.class);
            fonts.when(() -> RtsTrueTypeFont.bold(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.regular(anyFloat())).thenReturn(font);
            skin.when(CommanderSkin::palette).thenReturn(palette);
            ui.beginFrame();
            canvas.beginFrame();
            canvas.preview(null, row, plan, new HashSet<>(), 0, 0, 284, 50, mx, my, chosen::set, chosen::set);
            assertNull(ui.getDeferredTooltipText());
            assertTrue(ui.handleMouseClicked(mx, my, 0));
            assertNull(chosen.get());
            assertTrue(canvas.drag(mx + 3, my + 2));
        }
    }

    @Test void clickingTheBottleneckRevealsAndCentersItsMachineAndKeepsWheelZoomAnchored() {
        var press = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender", 1, -1, 48000,
                List.of(), List.of(), false, PLATE, 1, List.of());
        var machine = WorldStation.gtMachine(new BlockPos3(2, 64, 1), press.machineId, "Bender", 1, 23, -1);
        var plate = new RecipeTreeNode(PLATE, 1, 0, 1, press, machine, 1, false, false, "",
                List.of(RecipeTreeNode.fromStock(INGOT, 1, false)));
        var assemble = new RecipeStep("assemble", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(), List.of(), false, DEVICE, 1, List.of());
        var root = new RecipeTreeNode(DEVICE, 1, 0, 1, assemble, null, 1, false, false, "", List.of(plate));
        var stages = List.of(
                new ProductionPlan.PlannedStage(0, press, machine, 1, 1, Map.of(INGOT, 1), List.of()),
                new ProductionPlan.PlannedStage(1, assemble, null, 1, 1, Map.of(PLATE, 1), List.of(), Set.of(0)));
        var plan = ProductionPlan.ok(DEVICE, 1, stages, Map.of(INGOT, 1), Map.of(INGOT, 1), root);
        assertEquals(0, plan.timeline().bottleneck());

        var ui = new LiquidWidgets();
        var canvas = new RecipeTreeCanvas(ui, item -> null);
        var row = new ProductionQueue.QueueEntry(DEVICE, null, 1);
        var folds = new HashSet<>(Set.of("0"));
        var chosen = new AtomicReference<RecipeTreeNode>();
        var station = new AtomicReference<RecipeTreeNode>();
        var subtree = new AtomicReference<ProductionQueue.QueueEntry>();
        canvas.onSubtree(child -> subtree.set(ProductionQueue.childDraft(row, root, child)));
        var viewport = new AtomicReference<CommanderBounds>();
        var font = Mockito.mock(RtsTrueTypeFont.class);
        var palette = RtsTheme.resolvedPalette();
        try (var skin = Mockito.mockStatic(CommanderSkin.class);
             var renderer = Mockito.mockStatic(LiquidGlassRenderer.class);
             var icons = Mockito.mockStatic(RtsIcons.class);
             var fonts = Mockito.mockStatic(RtsTrueTypeFont.class);
             var stationIcons = Mockito.mockStatic(RecipeStations.class);
             var clock = Mockito.mockStatic(OrderTiming.class)) {
            skin.when(CommanderSkin::palette).thenReturn(palette);
            fonts.when(() -> RtsTrueTypeFont.bold(anyFloat())).thenReturn(font);
            fonts.when(() -> RtsTrueTypeFont.regular(anyFloat())).thenReturn(font);
            clock.when(() -> OrderTiming.timeline(plan)).thenReturn(plan.timeline());
            clock.when(() -> OrderTiming.estimate(plan.timeline(), false)).thenReturn("40:01");
            clock.when(() -> OrderTiming.bottleneck(plan, plan.timeline())).thenReturn("Bender 40:00");
            renderer.when(() -> LiquidGlassRenderer.pushClip(isNull(), anyDouble(), anyDouble(), anyDouble(), anyDouble()))
                    .thenAnswer(call -> {
                        viewport.set(new CommanderBounds(call.<Double>getArgument(1).intValue(), call.<Double>getArgument(2).intValue(),
                                call.<Double>getArgument(3).intValue(), call.<Double>getArgument(4).intValue()));
                        return null;
                    });
            Runnable draw = () -> {
                ui.beginFrame();
                canvas.beginFrame();
                canvas.options(false, null);
                canvas.draw(null, row, plan, folds, false, 0, 73, 284, 337, -1, -1, false, chosen::set, station::set);
                canvas.drawStatus(0, 0, 284, 36, -1, -1, folds);
                canvas.drawToolbar(0, 39, 284, -1, -1, folds);
            };
            draw.run();
            var box = viewport.get();
            assertEquals(73, box.y());
            assertTrue(ui.handleMouseClicked(box.cx(), 18, 0));
            assertTrue(folds.isEmpty());
            assertNull(chosen.get());
            assertNull(station.get());
            draw.run();
            assertTrue(ui.handleMouseClicked(box.cx(), box.cy(), 2));
            assertEquals(PLATE, subtree.get().target);
            assertTrue(subtree.get().hasRoutePin(PLATE));
            assertNull(chosen.get());
            assertNull(station.get());
            assertTrue(ui.handleMouseClicked(box.cx(), box.cy(), 0));
            assertSame(plate, chosen.get());
            assertNull(station.get());
            chosen.set(null);
            assertTrue(ui.handleMouseClicked(box.cx() - UiDensity.current().station * 3 / 4,
                    box.cy() - UiDensity.current().station / 4, 0));
            assertSame(plate, station.get());
            assertNull(chosen.get());
            assertFalse(canvas.wheel(box.cx(), box.y() - 12, 120));
            long initialZoom = canvas.zoomPercent();
            assertTrue(canvas.wheel(box.cx(), box.cy(), 120));
            long manualZoom = canvas.zoomPercent();
            assertTrue(manualZoom > initialZoom);
            // While the plan is being refreshed the details panel can change height twice.
            canvas.beginFrame();
            canvas.draw(null, row, plan, folds, false, 0, 0, 284, 386, -1, -1, true, chosen::set, station::set);
            assertEquals(manualZoom, canvas.zoomPercent());
            draw.run();
            assertEquals(manualZoom, canvas.zoomPercent());
            assertTrue(ui.handleMouseClicked(box.cx(), box.cy(), 0));
            assertSame(plate, chosen.get());

            // The narrow station group shows one machine at a time. A click after a wheel event
            // must not act on either the old picture or the unseen replacement before repaint.
            int side = UiDensity.current().station;
            var shelf = new RecipeShelf(RecipeTreeSummary.from(plan));
            shelf.layout(new CommanderBounds(box.x(), box.bottom() + 4, box.w(), side + 43), side + 4);
            var machines = shelf.groups.stream().filter(g -> g.kind == RecipeShelf.Kind.STATIONS).findFirst().orElseThrow();
            assertEquals(1, machines.visible());
            assertEquals(2, machines.cells.size());
            assertEquals(DEVICE, machines.cells.get(1).item());
            int sx = machines.bounds().cx(), sy = machines.bounds().cy();
            assertTrue(canvas.wheel(sx, sy, -120));
            assertTrue(ui.handleMouseClicked(sx, sy, 0));
            draw.run();
            chosen.set(null);
            assertTrue(ui.handleMouseClicked(box.cx(), box.cy(), 0));
            assertSame(plate, chosen.get());
            assertTrue(ui.handleMouseClicked(box.cx(), box.cy(), 1));
            assertEquals(Set.of("0/0"), folds);
            draw.run();
            assertTrue(ui.handleMouseClicked(sx, sy, 0));
            draw.run();
            assertTrue(ui.handleMouseClicked(box.cx(), box.cy(), 0));
            assertSame(root, chosen.get());
            assertEquals(Set.of("0/0"), folds);
        }
    }
}
