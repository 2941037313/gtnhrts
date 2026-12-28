package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi.QueueEntrySnapshot;
import com.gtnhrts.ui.screen.LiquidCommanderScreen.Route;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLine.PortBinding;
import com.gtnhrts.production.lines.ProductionLine.PortRole;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CommanderInteractionTest {
    @Test void dedicatedQueuePrefersTheActiveOrderThenTheSelectionWithinTheVisibleFilter() {
        var first = new QueueEntrySnapshot(0, ItemKey.of("minecraft:stone"), 1, null, null, false);
        var selected = new QueueEntrySnapshot(1, ItemKey.of("minecraft:glass"), 2, null, null, true);
        var running = new QueueEntrySnapshot(2, ItemKey.of("minecraft:furnace"), 3, null, null, false);
        assertSame(running, OrderBoard.initialOrder(List.of(first, selected, running), running));
        assertSame(selected, OrderBoard.initialOrder(List.of(first, selected), running));
        assertSame(first, OrderBoard.initialOrder(List.of(first), null));
        assertNull(OrderBoard.initialOrder(List.of(), running));
    }

    @Test void oneButtonClickIsOneStepEvenIfTheRequestedUnitIsABucket() {
        assertEquals(1000, OrderBoard.buttonStep(1000, 1000, false, false, true));
        assertEquals(-1000, OrderBoard.buttonStep(2000, -1, false, false, true));
        assertEquals(10_000, OrderBoard.buttonStep(10_000, 1, true, false, true));
        assertEquals(64_000, OrderBoard.buttonStep(64_000, 1, true, true, true));
        assertEquals(10, OrderBoard.buttonStep(10, 1, true, false, false));
        assertEquals(-64, OrderBoard.buttonStep(128, -1, false, true, false));
        assertEquals(64, 1 + OrderBoard.buttonStep(1, 1, false, true, false));
        assertEquals(10, 1 + OrderBoard.buttonStep(1, 1, true, false, false));
        assertEquals(64_000, 1000 + OrderBoard.buttonStep(1000, 1, false, true, true));
    }

    @Test void taskCountOnlyAffectsTheTopOfTheRecipeColumn() {
        for (var width : new int[]{562, 846, 1102, 1180}) {
            var body = new CommanderBounds(0, 0, width, 656).body();
            var split = CraftingLayout.fit(body);
            var right = split.recipes();
            assertEquals(body.x(), split.inventory().x());
            assertEquals(body.right(), right.right());
            assertEquals(split.inventory().right() + CommanderBounds.GAP, right.x());
            assertEquals(right, split.orderPanel());
            assertTrue(InventoryLayout.fit(split.inventory()).bagPitch() >= 20);
            int columns = VirtualGrid.columns(right, OrderBoard.TILE_WIDTH);
            // A queue tile has space for the item, its state and its estimated time on separate lines.
            assertTrue(columns >= 3);
            assertEquals(0, CraftingLayout.orderHeight(right, 0));
            assertEquals(102, CraftingLayout.orderHeight(right, 1));
            assertEquals(102, CraftingLayout.orderHeight(right, columns));
            assertEquals(164, CraftingLayout.orderHeight(right, columns + 1));
            for (int count : new int[]{0, 1, 30, 100, 1000}) {
                var library = right.below(CraftingLayout.orderHeight(right, count));
                assertTrue(library.h() >= 320);
                assertEquals(0, CraftingLayout.savedHeight(library, 0, 36));
                assertEquals(36, CraftingLayout.savedHeight(library, 1, 36));
                assertTrue(CraftingLayout.savedHeight(library, 1000, 36) <= library.h());
                assertEquals(right.bottom(), library.bottom());
            }
        }
        var tiny = new CommanderBounds(0, 0, 380, 315);
        assertNull(CraftingLayout.fit(tiny).inventory());
        var compact = CraftingLayout.fit(tiny);
        assertEquals(tiny, compact.recipes());
        var inventory = CraftingLayout.fit(tiny, 500, true);
        assertEquals(compact.recipes(), inventory.inventory());
        assertNull(inventory.recipes());
        assertNull(CraftingLayout.fit(tiny).orderPanel());
    }

    @Test void steppingThroughOrdersScrollsOnlyWhenTheNextTileIsClipped() {
        var position = new VirtualGrid.Position();
        position.remember(46, 6, 42);
        position.reveal(13, 6, 42, 210);
        assertEquals(46, position.offset(6, 42));
        position.reveal(6, 6, 42, 210);
        assertEquals(42, position.offset(6, 42));
        position.reveal(36, 6, 42, 210);
        assertEquals(84, position.offset(6, 42));
        position.reveal(0, 6, 42, 210);
        assertEquals(0, position.offset(6, 42));
    }

    @Test void queueFiltersAlwaysKeepTheCountWhenDraggedToNarrowWidths() {
        for (var title : List.of("异常", "Issues", "合成队列", "Queue")) {
            for (int count : new int[]{0, 4, 30, 100, 1000}) {
                assertEquals(Integer.toString(count), OrderBoard.filterCaption(title, count, 20, 11));
                assertEquals(title + " " + count, OrderBoard.filterCaption(title, count, 150, 12));
                String caption = OrderBoard.filterCaption(title, count, 53, 11);
                assertTrue(caption.endsWith(Integer.toString(count)));
                assertTrue(com.gtnhrts.ui.glass.RtsTrueTypeFont.bold(11).width(caption) <= 53);
            }
        }
    }

    @Test void queueKeepsIssueShapesAndTextDistinct() {
        var item = ItemKey.of("test:missing");
        var plan = ProductionPlan.fail(item, 10, java.util.Map.of(),
                List.of(new ProductionPlan.MissingRequirement(item, 3, "")), null, "");
        var missing = OrderBoard.state(false, false, null, null, plan);
        var report = new TaskReport(TaskReport.State.PAUSED, "", "", "", "", "");
        var paused = OrderBoard.state(true, true, null, report, plan);
        assertEquals(OrderBoard.State.SUPPLIES, missing);
        assertEquals(OrderBoard.State.PAUSED, paused);
        assertTrue(missing.issue() && paused.issue());
        assertTrue(missing.fault());
        assertTrue(OrderBoard.State.STATION.fault());
        assertTrue(OrderBoard.State.BLOCKED.fault());
        assertFalse(paused.fault());
        assertFalse(OrderBoard.State.WAIT.fault());
        assertFalse(OrderBoard.State.RUN.fault());
        assertFalse(OrderBoard.State.QUEUED.fault());
        assertNotEquals(missing.icon, paused.icon);
        assertNotEquals(missing.label(), paused.label());
        assertFalse(OrderBoard.state(true, true, null, null, null).issue());
        assertFalse(OrderBoard.state(false, false, null, null, null).issue());
    }

    @Test void queueDistinguishesMissingPatternsFromOrdinaryShortages() {
        var item = ItemKey.of("test:press");
        var part = ItemKey.of("test:plate");
        String reason = com.gtnhrts.client.RtsI18n.zhEn("缺少样板", "Missing pattern");
        var gap = new ProductionPlan.MissingRequirement(part, 2, reason);
        var plan = ProductionPlan.fail(item, 1, java.util.Map.of(), List.of(gap), null, "");
        var state = OrderBoard.state(false, false, null, null, plan);
        assertEquals(OrderBoard.State.PATTERN, state);
        assertTrue(state.fault());
        assertEquals(reason, state.label());
        var held = new TaskReport(TaskReport.State.HELD, "", "", "", "", "");
        assertEquals(state, OrderBoard.state(true, false, null, held, plan));
        assertEquals(OrderBoard.State.BLOCKED, OrderBoard.state(false, false, null, null,
                ProductionPlan.fail(item, 1, java.util.Map.of(), List.of(), null, "")));
    }

    @Test void settingsConsumeSelectionAndConstructionKeysBeforeReturningToTheWorld() {
        var modal = new LiquidOverlays();
        var ui = new LiquidWidgets();
        modal.open(LiquidOverlays.Sheet.SETTINGS);
        assertTrue(modal.handleKeyTyped(ui, '\r', 28, false, false, null));
        assertTrue(modal.isOpen());
        assertTrue(modal.handleKeyTyped(ui, (char) 0, 1, false, false, null));
        assertFalse(modal.isOpen());
    }

    @Test void stacksAndProductionBatchesAreIndependent() {
        assertEquals("2 组 × 64 + 2 件", OrderMaterials.split(130, 64, false));
        assertEquals("8 组 × 16 + 2 件", OrderMaterials.split(130, 16, false));
        assertEquals("130 件", OrderMaterials.split(130, 1, false));
        assertEquals("18 L", OrderMaterials.split(18, 64, true));
        assertEquals("2 桶 + 18 L", OrderMaterials.split(2018, 1, true));
        var hint = OrderMaterials.hint(130, 4);
        assertEquals(33, hint.batches());
        assertEquals(132, hint.produced());
        assertEquals(2, hint.remainder(130));
        assertNull(OrderMaterials.hint(Integer.MAX_VALUE, 2));
    }

    @Test void englishQuantitiesMatchSingleItemsBucketsAndStacks() {
        var previous = com.gtnhrts.client.RtsI18n.getLanguageOverrideForTest();
        try {
            com.gtnhrts.client.RtsI18n.setLanguageOverrideForTest("en_US");
            assertEquals("1 item", OrderMaterials.split(1, 64, false));
            assertEquals("1 stack × 64 + 1 item", OrderMaterials.split(65, 64, false));
            assertEquals("1 bucket + 18 L", OrderMaterials.split(1018, 64, true));
            assertEquals("2 stacks × 64 + 2 items", OrderMaterials.split(130, 64, false));
        } finally {
            com.gtnhrts.client.RtsI18n.setLanguageOverrideForTest(previous);
        }
    }

    @Test void batchAdjustmentsNeverSetZeroOrAnIncompleteBatch() {
        assertEquals(136, OrderMaterials.stepBatches(130, 1, false, false, 4, 9999));
        assertEquals(196, OrderMaterials.stepBatches(130, 1, true, false, 4, 9999));
        assertEquals(68, OrderMaterials.stepBatches(130, -1, false, true, 4, 9999));
        assertEquals(264, OrderMaterials.stepBatches(130, 1, true, true, 4, 9999));
        assertEquals(4, OrderMaterials.stepBatches(2, -1, true, false, 4, 9999));
        assertEquals(9996, OrderMaterials.stepBatches(8000, 1, true, true, 4, 9999));
    }

    @Test void neiFollowsTheActiveEditorAndKeepsExplicitClears() {
        var sync = new InventorySearch.Sync();
        assertEquals("铁锭", sync.update("", "铁锭", false).local());
        assertEquals("copper", sync.update("copper", "铁锭", true).remote());
        assertNull(sync.update("copper", "copper", false).remote());
        assertEquals("wire", sync.update("copper", "wire", false).local());
        sync.edited("");
        assertEquals("", sync.update("", "wire", false).remote());
        assertEquals("", sync.update("", "", false).local());
        sync.close();
        assertEquals("", sync.update("", "", false).local());
        assertNull(sync.update("local", null, false).remote());
        sync.close();
    }

    @Test void networkSlotsStaySquareAndBackpackStaysNineAcross() {
        for (int w : new int[]{320, 440, 560, 686, 790, 1024, 1280}) {
            for (int h : new int[]{220, 324, 415, 520, 680}) {
                var body = new CommanderBounds(11, 49, w, h);
                var layout = CraftingLayout.fit(body, 500, true);
                var dock = layout.orderPanel();
                var view = InventoryLayout.fit(layout.inventory());
                assertEquals((layout.inventory().w() - InventoryLayout.SCROLLBAR) / view.rowPitch(), view.columns());
                assertEquals(view.rowPitch(), view.cellWidth());
                assertEquals(InventoryLayout.PREFERRED_PITCH, view.rowPitch());
                if (view.bagPitch() > 0) assertEquals(view.bagPitch() * 9, view.bag().w());
                assertTrue(view.grid().w() >= view.columns() * view.cellWidth());
                assertEquals(0, view.poolRows(0));
                assertEquals(1, view.poolRows(1));
                assertEquals(view.visibleRows() + 1, view.poolRows(50_000));
                assertTrue(view.search().bottom() <= view.filters().y()
                        || view.search().right() < view.filters().x());
                assertTrue(view.filters().bottom() <= view.grid().y());
                assertTrue(view.grid().bottom() <= view.bag().y());
                assertEquals(body.bottom(), view.bag().bottom());
                assertTrue(view.visibleRows() > 0 && view.visibleRows() * view.rowPitch() <= body.h());
                assertEquals(0, view.scrollLimit(0));
                assertTrue(view.scrollLimit(50000) > 0);
                if (dock != null) assertTrue(view.grid().right() < dock.x());
            }
        }
    }

    @Test void referenceScreenHasRoomForMoreThanNineColumnsAndCanFoldTheBag() {
        var b = new CommanderBounds(11, 60, 690, 595);
        var dense = InventoryLayout.fit(b, 28, false);
        assertEquals(24, dense.columns());
        assertTrue(dense.visibleRows() >= 13);
        assertEquals(28, dense.bagPitch());
        var folded = InventoryLayout.fit(b, 28, true);
        assertEquals(dense.columns(), folded.columns());
        assertTrue(folded.visibleRows() >= dense.visibleRows() + 4);
        assertEquals(0, folded.bagPitch());
    }

    @Test void diagramKeepsExplicitIoDistinctFromPipesWasteAndSharedHatches() {
        var first = new BlockPos3(0, 44, 0);
        var second = new BlockPos3(1, 44, 0);
        var bus = new BlockPos3(0, 45, 1);
        var out = new BlockPos3(1, 45, 2);
        var waste = new BlockPos3(2, 45, 3);
        var shared = new BlockPos3(3, 45, 3);
        var oxygen = ItemKey.fluid("oxygen", "氧气");
        var mold = ItemKey.of("example:mold");
        var sink = new ProductionLine.Waste(waste, false, List.of(ItemKey.fluid("steam", "蒸汽")));
        var setup = new ProductionLine.Setup(List.of(oxygen, mold), List.of(), 12, sink, List.of(second));
        var line = new ProductionLine("line", "压缩", ProductionLine.Mode.SINGLE_MACHINE_PROXY, null, first,
                List.of(PortBinding.generic(bus, PortRole.INPUT_PORT)), List.of(PortBinding.generic(out, PortRole.OUTPUT_PORT)),
                List.of(), List.of(), true, setup);
        var map = LineDiagram.describe(line, pos -> WorldStation.gtMultiblock(pos, "gt.example", "压缩机", 3, 1,
                0, false, List.of(), List.of(shared), List.of(), List.of(shared), List.of()));
        assertEquals(first, map.machine().pos());
        assertEquals(2, map.inputs().size());
        assertEquals(bus, map.inputs().get(0).pos());
        assertEquals(LineDiagram.Kind.PIPE, map.inputs().get(1).kind());
        assertEquals(oxygen, map.inputs().get(1).material());
        assertEquals(List.of(out,waste), map.outputs().stream().map(LineDiagram.Node::pos).toList());
        assertEquals(List.of(LineDiagram.Kind.TOOL, LineDiagram.Kind.SHARED),
                map.attachments().stream().map(LineDiagram.Node::kind).toList());
        assertEquals(shared, map.attachments().get(1).pos());
        var offline = LineDiagram.describe(line, pos -> null);
        assertEquals(1, offline.attachments().size());
        assertEquals(mold, offline.attachments().get(0).material());
        assertEquals(map.inputs(), offline.inputs());
    }

    @Test void shellFitsEvenWhenNeiIsHiddenInTheSmallestWindow() {
        for (int width : new int[]{320, 492, 680, 1280, 2300}) {
            for (int height : new int[]{240,369,510,720}) {
                for (int ratio : new int[]{44,66,86}) {
                    for (double blend : new double[]{0,0.5,1}) {
                        var bounds = CommanderLayout.computeShellBounds(width,height,width / 2,height / 2,
                                blend > .5,ratio,blend);
                        assertTrue(bounds.shellX() >= 0 && bounds.shellX() + bounds.shellW() <= width);
                        assertTrue(bounds.shellY() >= 0 && bounds.shellY() + bounds.shellH() <= height);
                    }
                }
            }
        }
    }

    @Test void verticalNavigationKeepsPagesVisibleAndFoldsExtraPinsIntoOneButton() {
        assertEquals(6, ToolShelf.layout(900, 6).visible());
        assertTrue(ToolShelf.layout(286, 6).overflow());
        int pages = Route.PRIMARY.size();
        for (int height = 120; height <= 1040; height++) {
            for (int count = 0; count <= ToolShelf.TOOLS.size(); count++) {
                var layout = ToolShelf.layout(height, count);
                int pins = layout.slots() == 0 ? 0 : layout.slots() * layout.pitch() + 10;
                assertTrue(pages * layout.pitch() + pins <= height);
                assertTrue(layout.visible() >= 0 && layout.visible() <= count);
                if (height >= (pages + 1) * 26 + 10 && count > 0) {
                    assertTrue(layout.pitch() >= 26 && layout.pitch() <= 44);
                    assertEquals(count > layout.visible(), layout.overflow());
                }
            }
        }
    }

    @Test void frameKeepsSearchClearOfTheActionsAtBothEnds() {
        for (int w = 260; w <= 1400; w += 4) {
            var f = CommanderFrame.fit(new CommanderBounds(56, 44, w, 318), true);
            assertTrue(f.search().w() > 0);
            assertTrue(f.search().x() >= f.header().pad() + 3 * f.pitch());
            assertTrue(f.search().right() <= w - f.header().pad() - 5 * f.pitch());
            assertEquals(f.header().bottom(), f.rail().y());
            assertEquals(f.rail().right(), f.body().x());
            assertEquals(f.footer().y(), f.body().bottom());
            assertEquals(w >= 540, f.expanded());
        }
    }

    @Test void pinsAreDistinctAndOldInvalidIdsDoNotMoveMainPagesIntoTools() {
        assertEquals(List.of(Route.WORLD, Route.AI, Route.SPECIAL, Route.TINKERS),
                ToolShelf.decode("WORLD,WORLD,HOME,MISSING,AI,SPECIAL,TINKERS"));
        assertEquals(ToolShelf.TOOLS, ToolShelf.decode("WORLD,BLUEPRINTS,ORESIM,SPECIAL,TINKERS,AI"));
        assertTrue(ToolShelf.decode("").isEmpty());
    }
}
