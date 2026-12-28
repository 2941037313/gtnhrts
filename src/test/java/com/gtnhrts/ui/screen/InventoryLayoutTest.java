package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InventoryLayoutTest {
    @Test void feedbackNeverInterceptsAShiftClickEvenWithAMaximizedBackpack() {
        for (int width : new int[]{236, 380, 620, 830, 1164}) {
            for (int pitch : new int[]{0, 20, 36, 54, 64}) {
                for (boolean free : new boolean[]{true, false}) {
                    var layout = InventoryLayout.fitWithBag(new CommanderBounds(8, 42, width, 586), 24, false, pitch);
                    var grid = layout.backpack(220, 43);
                    var area = layout.noticeArea(free).move(220, 43);
                    for (int count : new int[]{1, 2}) {
                        for (int i = 0; i < count; i++) {
                            var card = PanelNotices.inArea(area, area.w(), i, count);
                            assertTrue(card.x() >= area.x() && card.right() <= area.right());
                            assertTrue(card.y() >= area.y() && card.bottom() <= area.bottom());
                            assertTrue(card.bottom() <= grid.top() - InventoryLayout.BAG_HEADER
                                    || card.x() >= grid.left() + grid.width());
                        }
                    }
                }
            }
        }
        var folded = InventoryLayout.fit(new CommanderBounds(0, 0, 800, 530), 24, true);
        assertNull(folded.noticeArea(true));
    }

    @Test void defaultIsRoomyAcrossGuiScalesAndExistingChoicesKeepTheirIds() {
        int saved = RtsConfig.uiDensity;
        try {
            RtsConfig.uiDensity = RtsConfig.DEFAULT_UI_DENSITY;
            assertEquals(UiDensity.COMFORTABLE, UiDensity.current());
            assertEquals(34, InventoryLayout.slotPitch(1280, 1280));
            assertEquals(34, InventoryLayout.slotPitch(1280, 640));
            var view = InventoryLayout.fit(new CommanderBounds(0, 0, 800, 530));
            assertEquals(34, view.rowPitch());
            assertEquals(34, view.bagPitch());
            assertEquals(40, DeviceGrid.pitch());
            RtsConfig.uiDensity = 1;
            assertEquals(UiDensity.STANDARD, UiDensity.current());
            RtsConfig.uiDensity = 2;
            assertEquals(UiDensity.COMPACT, UiDensity.current());
        } finally {
            RtsConfig.uiDensity = saved;
        }
    }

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
                    var view = InventoryLayout.fit(area, InventoryLayout.PREFERRED_PITCH, false);
                    assertEquals(fixed, view);
                    assertTrue(Math.abs(view.grid().x() - view.bag().x()) <= view.rowPitch() / 2);
                    assertTrue(view.bag().x() >= area.x());
                    assertTrue(view.besideBag().x() >= view.bag().right());
                    if (view.besideBag().w() > 0) assertEquals(area.right(), view.besideBag().right());
                    assertEquals(9 * view.bagPitch(), view.bag().w());
                    assertTrue(view.bag().right() <= area.right());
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

    @Test void standardTracksTheNearestNeiPitchWhileExplicitDensitiesStayFixed() {
        assertEquals(28, UiDensity.slotPitch(1280, 1280, true, UiDensity.STANDARD));
        assertEquals(30, UiDensity.slotPitch(1280, 1047, true, UiDensity.STANDARD));
        assertEquals(32, UiDensity.slotPitch(1280, 427, true, UiDensity.STANDARD));
        for (var density : UiDensity.values()) {
            assertEquals(density.slot, UiDensity.slotPitch(1280, 640, false, density));
            if (density != UiDensity.STANDARD) {
                assertEquals(density.slot, UiDensity.slotPitch(1280, 640, true, density));
                assertEquals(density.slot, UiDensity.slotPitch(1280, 1280, true, density));
            }
        }
        for (int gui : new int[]{1920, 1280, 960, 640, 480, 427, 320}) {
            int pitch = InventoryLayout.slotPitch(1280, gui);
            int sprite = pitch - 2 * (1 + InventoryLayout.iconInset(pitch));
            assertEquals(pitch * 16 / 18d, sprite, 1d);
            for (int width : new int[]{218, 550, 830, 1086, 1164}) {
                var area = new CommanderBounds(18, 46, width, 604);
                var view = InventoryLayout.fit(area, pitch, false);
                assertEquals(pitch, view.rowPitch());
                assertEquals((width - InventoryLayout.SCROLLBAR) / pitch, view.columns());
                assertEquals(Math.min(pitch, width / 9), view.bagPitch());
                assertEquals(9 * view.bagPitch(), view.bag().w());
                assertTrue(view.grid().bottom() <= view.divider().y());
            }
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
                        int nei = InventoryLayout.slotPitch(width, mcW);
                        var view = InventoryLayout.fit(remaining, nei, false);
                        assertEquals(nei, view.rowPitch());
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

    @Test void visibleRangeIncludesClippedRowsAndStopsAtTheLastResult() {
        for (var density : UiDensity.values()) for (int width : new int[]{280, 639, 640, 1024}) {
            var v = InventoryLayout.fit(new CommanderBounds(4, 21, width, 600), density.slot, false);
            assertEquals(width >= 640, v.search().y() == v.filters().y());
            if (width >= 640) assertTrue(v.search().w() - v.search().h() - 4 >= 180);
            if (width == 640) assertEquals(180 + v.search().h() + 4, v.search().w());
            assertEquals(0, v.firstVisible(0, 0));
            assertEquals(1, v.firstVisible(0, 12));
            assertEquals(12, v.lastVisible(1, 12));
            assertEquals(1 + v.columns(), v.firstVisible(v.rowPitch(), 9999));
            assertEquals(v.columns() * (v.visibleRows() + 1), v.lastVisible(3, 9999));
            assertEquals(9999, v.lastVisible(v.scrollLimit(9999), 9999));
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
                var crafting = PatternEditor.IngredientGrid.fit(box, true, 9, 36);
                assertEquals(3, crafting.columns());
                assertEquals(3, crafting.rows());
                if (height >= 54) assertTrue(3 * crafting.pitch() <= height);
                var machine = PatternEditor.IngredientGrid.fit(box, false, 23, 36);
                assertTrue(machine.width() + 2 * machine.pitch() <= width);
                assertTrue(machine.pitch() <= 36);
                assertEquals((int) Math.ceil(23d / machine.columns()), machine.rows());
                assertEquals(Math.min(23, (width - 9) / machine.pitch() - 2), machine.columns());
                assertEquals(1, PatternEditor.IngredientGrid.fit(box, false, 1, 36).columns());
            }
        }
    }

    @Test void lightAndDarkCountsUseTheSameGlyphsScaleAndBaseline() {
        String previous = RtsConfig.uiThemeId;
        try {
            assertEquals(0xFFFFFFFF, SlotBadge.INK);
            assertEquals(0xFF242424, SlotBadge.shadow(true));
            RtsConfig.uiThemeId = "trm-dark";
            var dark = RtsTrueTypeFont.quantity(SlotBadge.fontSize(34));
            var first = SlotBadge.measure(dark, "318ML", 0, 0, 34, SlotBadge.INK);
            checkCountSizes(SlotBadge.INK);
            RtsConfig.uiThemeId = "trm-light";
            var light = RtsTrueTypeFont.quantity(SlotBadge.fontSize(34));
            var second = SlotBadge.measure(light, "318ML", 0, 0, 34, SlotBadge.LIGHT_INK);
            assertSame(dark, light);
            assertEquals(first.x(), second.x());
            assertEquals(first.y(), second.y());
            assertEquals(first.scale(), second.scale());
            assertEquals(0xFF182D43, second.color());
            assertEquals(0xFFE7EFF7, SlotBadge.shadow(false));
            checkCountSizes(SlotBadge.LIGHT_INK);
        } finally {
            RtsConfig.uiThemeId = previous;
        }
    }

    private static void checkCountSizes(int color) {
        for (int size : new int[]{14, 16, 18, 19, 20, 22, 24, 26, 28, 30, 32, 34, 36, 40, 48, 54}) {
            var font = RtsTrueTypeFont.quantity(SlotBadge.fontSize(size));
            for (String count : new String[]{"1", "64", "128", "99K", "287ML", "318ML", "6.1ML", "9999L", "999ML", "2.1GL", "合成", "Craft"}) {
                String description = size + "px " + count;
                var label = SlotBadge.measure(font, count, 17, 23, size, color);
                float width = font.width(count), height = Math.min(font.height(), SlotBadge.fontSize(size));
                float scale = label.scale();
                assertTrue(scale > 0 && scale <= 1, description);
                double top = label.y() - 23 + (font.height() - height) * scale / 2;
                double left = label.x() - 17;
                assertTrue(left >= 1, description);
                assertTrue(top >= Math.floor(size / 2d) - .001, description);
                // The same one-pixel shadow is used for short counts and compressed fluid units.
                assertEquals(size - 1, left + Math.ceil(width * scale) + 1, .001, description);
                assertEquals(size - 1, top + Math.ceil(height * scale) + 1, .001, description);
                if (count.equals("64")) assertTrue(height * scale >= Math.min(14, size * .32), description);
                if (count.equals("128")) assertTrue(height * scale >= Math.min(12, size * .28), description);
                if (count.equals("287ML") && size >= 24) assertTrue(height * scale >= 6, description);
                if (count.equals("99K") && size == 24) assertTrue(height * scale >= 8, description);
            }
        }
    }
}
