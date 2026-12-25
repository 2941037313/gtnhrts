package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InventoryLayoutTest {
    @Test void resultAndOrderCountsNeverMoveAnyOfThe36BackpackSlots() {
        for (var window : new CommanderBounds[]{new CommanderBounds(0, 0, 846, 656),
                new CommanderBounds(0, 0, 562, 656), new CommanderBounds(0, 0, 1102, 656)}) {
            var desk = CraftingLayout.fit(window.body());
            var area = desk.inventory();
            var fixed = InventoryLayout.fit(area);
            var bag = fixed.backpack(0, 0);
            for (int count : new int[]{0, 17, 100, 1000}) {
                for (int orders : new int[]{0, 1, 30}) {
                    int queueHeight = CraftingLayout.orderHeight(desk.recipes(), orders);
                    assertEquals(orders == 0, queueHeight == 0);
                    var view = InventoryLayout.fit(area, 22, false);
                    assertEquals(fixed, view);
                    assertEquals(view.grid().x(), view.bag().x());
                    assertEquals(view.grid().right() - InventoryLayout.SCROLLBAR, view.bag().right());
                    assertEquals(Math.min((count + view.columns() - 1) / view.columns(), view.visibleRows() + 1),
                            view.poolRows(count));
                    assertEquals(area.bottom(), view.bag().bottom());
                    var live = view.backpack(0, 0);
                    for (int cell = 0; cell < 36; cell++) {
                        assertEquals(bag.index(cell), live.at(bag.x(cell), bag.y(cell)));
                        assertEquals(-1, live.at(bag.x(cell) + bag.slotWidth(cell), bag.y(cell)));
                    }
                }
            }
        }
    }

    @Test void referenceSizesStayDenseWithoutStretchingForGuiScaleOrHiddenNei() {
        for (int[] scenario : new int[][]{
                {66, 960, 540, 830, 604, 18, 15}, {44, 960, 540, 550, 608, 12, 18},
                {86, 960, 540, 1086, 604, 24, 15}, {66, 640, 360, 828, 574, 18, 14},
                {0, 960, 540, 1164, 634, 25, 16}}) {
            var shell = CommanderLayout.computeShellBounds(1280, 720, scenario[1], scenario[2],
                    scenario[0] != 0, scenario[0], scenario[0] == 0 ? 0 : 1);
            var body = new CommanderBounds(0, 0, shell.shellW(), shell.shellH()).body();
            var desk = CraftingLayout.fit(body);
            var view = InventoryLayout.fit(desk.inventory());
            assertArrayEquals(scenario, new int[]{scenario[0], scenario[1], scenario[2], body.w(), body.h(),
                    view.columns(), view.visibleRows()});
            assertEquals(22, view.rowPitch());
            assertEquals(60, view.grid().y() - body.y());
            assertEquals(desk.recipes(), desk.orderPanel());
            assertEquals(view.bag(), InventoryLayout.fit(body.before(desk.orderPanel().w() + CommanderBounds.GAP)).bag());
        }
    }

    @Test void guiScalesAndWindowWidthsKeepAllSlotsClearOfTheOrderPanel() {
        for (int width : new int[]{492, 854, 1280, 1536}) {
            for (int height : new int[]{369, 540, 720}) {
                for (int scale : new int[]{1, 2, 3, 4}) {
                    int mcW = Math.max(320, width / scale), mcH = Math.max(240, height / scale);
                    for (int percent : new int[]{44, 66, 86}) {
                        var shell = CommanderLayout.computeShellBounds(width, height, mcW, mcH, true, percent, 1);
                        var window = new CommanderBounds(0, 0, shell.shellW(), shell.shellH());
                        var body = window.below(window.headerHeight()).inset(window.pad());
                        var layout = CraftingLayout.fit(body, 500, true);
                        var dock = layout.orderPanel();
                        var remaining = layout.inventory();
                        int nei = Math.round(18f * width / mcW);
                        var view = InventoryLayout.fit(remaining, nei, false);
                        assertTrue(view.rowPitch() >= 20 && view.rowPitch() <= 24);
                        assertTrue(view.visibleRows() >= 1);
                        assertEquals(0, view.grid().h() % view.rowPitch());
                        assertEquals(view.columns() * view.rowPitch() + InventoryLayout.SCROLLBAR, view.grid().w());
                        assertTrue(view.grid().right() <= remaining.right());
                        assertTrue(view.bagPitch() >= 20);
                        var bag = view.backpack(0, 0);
                        assertTrue(bag.x(35) + bag.slotWidth(35) <= remaining.right());
                        assertTrue(bag.y(35) + bag.pitch() <= body.bottom());
                        if (dock != null) assertTrue(view.bag().right() < dock.x());
                    }
                }
            }
        }
    }

    @Test void resizingKeepsThePreviouslyVisibleItemOnTheFirstLine() {
        var area = new CommanderBounds(10, 40, 786, 452);
        var wide = InventoryLayout.fit(area, 27, false);
        var narrow = InventoryLayout.fit(CraftingLayout.fit(area).inventory(), 27, false);
        int offset = 923 * wide.rowPitch() + 7;
        var scroll = new InventoryLayout.Scroll();
        for (int i = 0; i < 5; i++) {
            scroll.save(wide, offset);
            int next = scroll.offset(narrow);
            int first = next / narrow.rowPitch() * narrow.columns();
            assertTrue(first <= 923 * wide.columns() && first + narrow.columns() > 923 * wide.columns());
            scroll.save(narrow, next);
            assertEquals(offset, scroll.offset(wide));
        }
        assertEquals(offset, scroll.offset(InventoryLayout.fit(area, 27, true)));
        scroll.reset();
        assertEquals(0, scroll.offset(narrow));
    }

    @Test void patternsKeepCraftingPositionsWhileMachineInputsWrapBeforeTheOutput() {
        for (int width : new int[]{160, 220, 400}) {
            for (int height : new int[]{40, 54, 96, 300}) {
                var box = new CommanderBounds(0, 0, width, height);
                var crafting = PatternEditor.IngredientGrid.fit(box, true, 9);
                assertEquals(3, crafting.columns());
                assertEquals(3, crafting.rows());
                if (height >= 54) assertTrue(3 * crafting.pitch() <= height);
                var machine = PatternEditor.IngredientGrid.fit(box, false, 23);
                assertTrue(machine.width() + 2 * machine.pitch() <= width);
                assertTrue(machine.pitch() <= 32);
                assertEquals((int) Math.ceil(23d / machine.columns()), machine.rows());
                if (width >= 220) assertTrue(machine.columns() > 3);
                assertEquals(1, PatternEditor.IngredientGrid.fit(box, false, 1).columns());
            }
        }
    }

    @Test void largeCountsAndFluidUnitsStayInTheBottomHalfIncludingTheirShadow() {
        var font = RtsTrueTypeFont.bold(10);
        for (int size : new int[]{14, 16, 18, 19, 22, 26, 30, 32}) {
            for (String count : new String[]{"1", "64", "9999L", "999ML", "2.1BL", "合成", "Craft"}) {
                float width = font.width(count), height = font.height();
                float scale = SlotBadge.scale(size, width, height);
                assertTrue((width + 1) * scale <= size);
                assertTrue((height + 1) * scale <= size / 2f);
            }
        }
    }
}
