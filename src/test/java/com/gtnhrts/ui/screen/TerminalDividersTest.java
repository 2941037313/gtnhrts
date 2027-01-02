package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.screen.TerminalDividers.Axis;
import com.gtnhrts.ui.screen.TerminalDividers.Grip;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TerminalDividersTest {
    private static final CommanderBounds BODY = new CommanderBounds(8, 44, 830, 604);

    @Test void separatePagesHaveNoSpuriousColumnDividerAndNoDock() {
        for (var body : List.of(BODY, BODY.left(380))) {
            for (boolean inventory : new boolean[]{true, false}) {
                var view = CraftingLayout.page(body, false, 490, inventory);
                assertEquals(body, inventory ? view.inventory() : view.recipes());
                assertNull(inventory ? view.recipes() : view.inventory());
                assertFalse(view.sideBySide());
                assertNull(view.divider());
                assertNull(view.orderPanel());
                assertEquals(CraftingLayout.fit(body, 490, inventory), CraftingLayout.page(body, true, 490, inventory));
            }
        }
    }

    @Test void globalSearchSeparatesInventoryPatternsAndQueue() {
        var routes = List.of(LiquidCommanderScreen.Route.HOME, LiquidCommanderScreen.Route.INVENTORY,
                LiquidCommanderScreen.Route.CRAFTING, LiquidCommanderScreen.Route.TASKS, LiquidCommanderScreen.Route.QUEUE);
        var terms = List.of(
                List.of("总览", "overview"),
                List.of("终端", "库存", "terminal", "inventory"),
                List.of("样板", "配方", "合成", "我的配方", "patterns", "crafting"),
                List.of("合成任务列表", "任务列表", "合成队列", "队列", "orders", "queue", "Crafting queue", "QUEuE", "tasks", "Crafting tasks"),
                List.of("合成树", "tree", "craft tree"));
        for (int i = 0; i < routes.size(); i++) {
            for (String term : terms.get(i)) {
                var hits = routes.stream().filter(r -> LiquidCommanderScreen.GlobalSearchPolicy
                        .matchesRoute(r.name(), r.label + " " + r.labelEn, term)).toList();
                assertEquals(List.of(routes.get(i)), hits, term);
            }
        }
    }

    @Test void narrowCombinedModeUsesTheExistingPrimaryTabsAndTheEntirePage() {
        int threshold = CraftingLayout.MIN_INVENTORY + CommanderBounds.GAP + CraftingLayout.MIN_RECIPES;
        var tiny = BODY.left(threshold - 1);
        for (boolean inventory : new boolean[]{true, false}) {
            var layout = CraftingLayout.fit(tiny, 500, inventory);
            assertNull(layout.divider());
            assertNull(layout.orderPanel());
            assertNull(inventory ? layout.recipes() : layout.inventory());
            assertEquals(tiny, inventory ? layout.inventory() : layout.recipes());
        }
        var split = CraftingLayout.fit(BODY.left(threshold));
        assertEquals(3, VirtualGrid.columns(split.recipes(), OrderBoard.TILE_WIDTH));
        assertNotNull(split.divider());
    }

    @Test void columnExtremesPreserveBothPanesAndAllBackpackHitBoxes() {
        for (int width : new int[]{490, 550, 830, 1086, 1164}) {
            var body = new CommanderBounds(13, 50, width, 574);
            var layout = CraftingLayout.fit(body);
            var grip = new Grip(Axis.COLUMNS, layout.divider(), layout.inventory().w(), width - CommanderBounds.GAP);
            for (int dx : new int[]{-10000, -57, 0, 1, 103, 10000}) {
                var split = CraftingLayout.fit(body, grip.value(dx), true);
                var left = split.inventory();
                var right = split.recipes();
                assertTrue(left.w() >= CraftingLayout.MIN_INVENTORY);
                assertTrue(right.w() >= CraftingLayout.MIN_RECIPES);
                assertEquals(left.right(), split.divider().x());
                assertEquals(right.x(), split.divider().right());
                assertEquals(body.right(), right.right());
                assertEquals(right, split.orderPanel());
                for (int pitch : new int[]{0, 1, 22, 29, 42, 64, 9999}) {
                    var view = InventoryLayout.fitWithBag(left, 22, false, pitch);
                    assertTrue(view.grid().bottom() <= view.divider().y());
                    assertEquals(view.bag().y(), view.divider().bottom());
                    assertTrue(view.bagPitch() >= 20 && view.bagPitch() <= view.maxBagPitch());
                    assertTrue(view.visibleRows() > 0);
                    var slots = view.backpack(101, 27);
                    int sum = 0;
                    for (int cell = 0; cell < 36; cell++) {
                        int x = slots.x(cell), y = slots.y(cell);
                        int w = slots.slotWidth(cell), h = slots.slotSize();
                        assertEquals(slots.index(cell), slots.at(x + w - 1, y + h - 1));
                        assertEquals(-1, slots.at(x + w, y));
                        assertEquals(-1, slots.at(x, y + h));
                        sum += w + 2;
                    }
                    assertEquals(36 * view.bagPitch(), sum);
                    assertEquals(body.bottom() + 27, slots.y(35) + slots.pitch());
                }
            }
        }
    }

    @Test void bagDividerResizesFourRowsTogetherAndNeverMovesTheStorageOrigin() {
        var left = CraftingLayout.fit(BODY).inventory();
        var initial = InventoryLayout.fit(left);
        var grip = new Grip(Axis.BACKPACK, initial.divider(), initial.bagPitch(), initial.maxBagPitch());
        assertEquals(InventoryLayout.MIN_PITCH, grip.value(2000));
        assertEquals(initial.maxBagPitch(), grip.value(-2000));
        for (int delta : new int[]{-32, 0, 12, 64}) {
            var result = InventoryLayout.fitWithBag(left, initial.rowPitch(), false, grip.value(delta));
            assertEquals(initial.bag().y() + Math.min(delta, 4 * (initial.bagPitch() - InventoryLayout.MIN_PITCH)),
                    result.bag().y());
            assertEquals(initial.grid().y(), result.grid().y());
            assertEquals(initial.bag().bottom(), result.bag().bottom());
        }
    }

    @Test void queueDividerUsesWholeRowsAndReleasesAllSpaceWhenEmpty() {
        var right = CraftingLayout.fit(BODY).recipes();
        int max = CraftingLayout.maxOrderRows(right, 1000);
        int step = OrderBoard.TILE_HEIGHT;
        var grip = new Grip(Axis.ORDERS, right, 3, max);
        assertEquals(1, grip.value(-2000));
        assertEquals(max, grip.value(2000));
        assertEquals(2, grip.value(-step));
        assertEquals(4, grip.value(step));
        for (int rows = 1; rows <= max + 1; rows++) {
            assertEquals(0, CraftingLayout.orderHeight(right, 0, rows));
            assertEquals(CraftingLayout.orderHeight(right, 1, 1), CraftingLayout.orderHeight(right, 1, rows));
            int height = CraftingLayout.orderHeight(right, 1000, rows);
            assertEquals(CraftingLayout.SEPARATION + Math.min(rows, max) * step + CommanderBounds.GAP, height);
            assertTrue(right.h() - height >= 214);
        }
    }
}
