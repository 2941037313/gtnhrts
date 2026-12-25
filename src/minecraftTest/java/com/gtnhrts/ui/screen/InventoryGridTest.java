package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.MCHelper;
import com.cleanroommc.modularui.api.widget.Interactable;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.screen.TerminalCatalog.Row;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InventoryGridTest {
    private static void point(ModularScreen screen, int x, int y) {
        screen.getContext().updateState(x, y, 0);
        screen.onFrameUpdate();
    }

    private static void press(ModularScreen screen, int button) {
        screen.onMousePressed(button);
        screen.onMouseRelease(button);
    }

    private static void close(ModularScreen screen) {
        screen.getPanelManager().closeAll();
        screen.getPanelManager().dispose();
    }

    // Run the actual MUI binding pass without drawing the item textures or requiring a GL context.
    private static void paint(ModularScreen screen, InventoryGrid grid) {
        for (var cell : grid.getChildren())
            cell.drawBackground(screen.getContext(), cell.getWidgetTheme(screen.getCurrentTheme()));
    }

    @Test void singleRowEndsAtTheLastResultAndDoesNotScrollOverTheBackpack() {
        var window = new CommanderBounds(60, 18, 596, 402);
        var row = new Row(ItemKey.of("test:ore"), 64, false);
        var rows = Collections.nCopies(17, row);
        var layout = InventoryLayout.fit(window.local().below(30).inset(8), 27, false);
        var clicks = new ArrayList<Row>();
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), window, 720, 450,
                "gtnhrts.light", k -> k.root.child(new InventoryGrid(k, layout, () -> rows, 999,
                        key -> null, item -> {}, (item, button) -> clicks.add(item))));
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class);
             var renderer = Mockito.mockStatic(LiquidGlassRenderer.class)) {
            var grid = (InventoryGrid) screen.getMainPanel().getChildren().get(0);
            assertEquals(0, grid.offset());
            assertEquals(layout.grid().h(), grid.getArea().height);
            assertEquals(layout.columns(), grid.getChildren().size());
            assertFalse(grid.getScrollArea().mouseScroll(6, 6, -120, false));
            int x = grid.getArea().x + rows.size() * layout.rowPitch() - 1;
            int y = grid.getArea().y + layout.rowPitch() - 1;
            point(screen, x, y);
            paint(screen, grid);
            press(screen, 0);
            assertEquals(List.of(row), clicks);
            point(screen, x + 1, y);
            paint(screen, grid);
            press(screen, 0);
            point(screen, x, y + 1);
            press(screen, 0);
            point(screen, x, window.y() + layout.bag().y() - 1);
            press(screen, 0);
            assertEquals(List.of(row), clicks);
        } finally { close(screen); }
    }

    @Test void scrollingAndRefreshingCanOnlyActivateTheLastPaintedItem() {
        var window = new CommanderBounds(70, 24, 376, 330);
        var layout = InventoryLayout.fit(window.local().below(30).inset(6), 18, false);
        var filler = new Row(ItemKey.of("test:filler"), 1, false);
        var first = new Row(ItemKey.of("test:first"), 12, true);
        var second = new Row(ItemKey.of("test:second"), 33, false);
        var last = new Row(ItemKey.of("test:last"), 0, true);
        int columns = layout.columns(), pitch = layout.rowPitch();
        var rows = new ArrayList<>(Collections.nCopies(3000 * columns + 1, filler));
        rows.set(3 * columns, first);
        rows.set(4 * columns, second);
        rows.set(rows.size() - 1, last);
        var hover = new ArrayList<Row>();
        var clicks = new ArrayList<Row>();
        var buttons = new ArrayList<Integer>();
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), window, 540, 390,
                "gtnhrts.dark", k -> k.root.child(new InventoryGrid(k, layout, () -> rows, 3 * pitch,
                        key -> null, hover::add, (row, button) -> { clicks.add(row); buttons.add(button); })));
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class);
             var renderer = Mockito.mockStatic(LiquidGlassRenderer.class)) {
            var grid = (InventoryGrid) screen.getMainPanel().getChildren().get(0);
            var box = layout.grid().move(window.x(), window.y());
            int x = box.x() + 6, y = box.y() + pitch - 1;
            assertEquals(3 * pitch, grid.offset());
            point(screen, x, y);
            paint(screen, grid);
            assertEquals(List.of(first), hover);
            press(screen, 1);
            assertEquals(List.of(first), clicks);

            // The pointer now hits the second row even though the first visible row has not changed.
            grid.syncPosition(grid.offset() + 4);
            point(screen, x, y);
            press(screen, 0);
            assertEquals(List.of(first), clicks);
            paint(screen, grid);
            assertEquals(List.of(first, second), hover);
            press(screen, 2);
            rows.set(4 * columns, filler);
            press(screen, 0);
            assertEquals(List.of(first, second), clicks);

            // A wheel event must not leave a pending animation when a filter resets the grid.
            var area = grid.getScrollArea();
            assertTrue(area.mouseScroll(6, 6, -120, false));
            assertEquals(4 * pitch + 4, grid.offset());
            assertFalse(area.getScrollY().isAnimating());
            grid.syncPosition(0);
            assertTrue(area.mouseScroll(6, 6, -120, false));
            assertEquals(pitch, grid.offset());
            assertTrue(area.mouseScroll(6, 6, 120, false));
            assertEquals(0, grid.offset());

            point(screen, box.right() - 2, box.y() + 2);
            screen.onMousePressed(0);
            point(screen, box.right() - 2, box.bottom() - 1);
            assertTrue(screen.onMouseDrag(0, 100));
            screen.onMouseRelease(0);
            assertEquals(layout.scrollLimit(rows.size()), grid.offset());
            point(screen, x, box.bottom() - 1);
            paint(screen, grid);
            press(screen, 0);
            point(screen, x + pitch, box.bottom() - 1);
            paint(screen, grid);
            press(screen, 0);
            point(screen, x, box.bottom());
            press(screen, 0);
            assertEquals(List.of(first, second, last), hover);
            assertEquals(hover, clicks);
            assertEquals(List.of(1, 2, 0), buttons);
            rows.subList(1, rows.size()).clear();
            grid.syncPosition(grid.offset());
            assertEquals(0, grid.offset());
            assertFalse(area.mouseScroll(6, 6, -120, false));
        } finally { close(screen); }
    }

    @Test void backpackButtonsAndHeldStacksHaveIdenticalHitAreas() {
        var window = new CommanderBounds(46, 20, 346, 285);
        var bag = new TerminalInventoryGrid(window.x() + 12, window.y() + 123, 24, 286);
        var pressed = new ArrayList<Integer>();
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), window, 460, 340,
                "gtnhrts.light", k -> {
                    for (int start : new int[]{0, 27}) {
                        var grid = InventoryGrid.backpack(k, bag, start, start == 0 ? 3 : 1,
                                index -> null, stack -> fail(), (index, button) -> pressed.add(index));
                        k.root.child(grid.pos(bag.left() - window.x(), bag.y(start) - window.y()));
                    }
                });
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class)) {
            for (int cell = 0; cell < 36; cell++) {
                int x = bag.x(cell), y = bag.y(cell);
                int w = bag.slotWidth(cell), h = bag.slotSize();
                for (int dx : new int[]{0, w - 1, w, w + 1}) {
                    for (int dy : new int[]{0, h - 1, h, h + 1}) {
                        pressed.clear();
                        point(screen, x + dx, y + dy);
                        press(screen, 0);
                        int expected = dx < w && dy < h ? bag.index(cell) : -1;
                        assertEquals(expected, bag.at(x + dx, y + dy));
                        assertEquals(expected < 0 ? List.of() : List.of(expected), pressed);
                    }
                }
            }
            point(screen, bag.left(), bag.y(27) - 1);
            press(screen, 0);
            assertTrue(pressed.isEmpty());
        } finally { close(screen); }
    }
}
