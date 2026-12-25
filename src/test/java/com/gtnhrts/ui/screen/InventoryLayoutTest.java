package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InventoryLayoutTest {
    @Test void shortListsAndSmallSearchResultsDoNotLeaveEmptyRowsAboveTheBackpack() {
        var area = new CommanderBounds(11, 60, 690, 595);
        for (int pitch : new int[]{18, 21, 24, 28, 32}) {
            var small = InventoryLayout.fit(area, pitch, false, 17);
            assertEquals(pitch, small.rowPitch());
            assertEquals((area.w() - InventoryLayout.SCROLLBAR) / pitch, small.columns());
            assertEquals(pitch, small.grid().h());
            assertEquals(small.grid().x(), small.bag().x());
            assertEquals(small.grid().bottom(), small.bag().y());
            assertTrue(small.sideRoom());
            var extra = InventoryLayout.fit(area, pitch, false, small.columns() + 1);
            assertEquals(2 * pitch, extra.grid().h());
            assertEquals(0, extra.scrollLimit(extra.columns() + 1));
            var empty = InventoryLayout.fit(area, pitch, false, 0);
            assertEquals(0, empty.poolRows(0));
            assertTrue(empty.grid().h() >= 28);
            assertEquals(pitch, empty.bagPitch());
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
                        var dock = InventoryLayout.dock(body);
                        var remaining = dock == null ? body : body.before(dock.w() + window.pad());
                        int nei = Math.round(18f * width / mcW);
                        var view = InventoryLayout.fit(remaining, nei, false, 50_000);
                        assertTrue(view.rowPitch() >= 18 && view.rowPitch() <= 32);
                        assertTrue(view.visibleRows() >= 1);
                        assertEquals(0, view.grid().h() % view.rowPitch());
                        assertEquals(view.columns() * view.rowPitch() + InventoryLayout.SCROLLBAR, view.grid().w());
                        assertTrue(view.grid().right() <= remaining.right());
                        assertTrue(view.bagPitch() >= 18);
                        var bag = new TerminalInventoryGrid(view.bag().x(), view.bag().y() + InventoryLayout.BAG_HEADER,
                                view.bagPitch());
                        assertTrue(bag.x(35) + bag.pitch() <= remaining.right());
                        assertTrue(bag.y(35) + bag.pitch() <= body.bottom());
                        if (dock != null) assertTrue(view.bag().right() < dock.x());
                    }
                }
            }
        }
    }

    @Test void dockingKeepsThePreviouslyVisibleItemOnTheFirstLine() {
        var area = new CommanderBounds(10, 40, 786, 452);
        var wide = InventoryLayout.fit(area, 27, false);
        var narrow = InventoryLayout.fit(area.before(InventoryLayout.dock(area).w() + 12), 27, false);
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
