package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.MCHelper;
import com.cleanroommc.modularui.api.widget.Interactable;
import com.cleanroommc.modularui.widget.Widget;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class DeviceGridTest {
    @Test void craftingTerminalUsesThePartIconProviderAndProvidesAnMeFallbackGlyph() {
        var station = WorldStation.aeTerminal(new BlockPos3(1, 52, 1), "AE2", true);
        var original = new ItemStack(new Item(), 1, 41);
        try (var minecraft = Mockito.mockStatic(Minecraft.class);
             var terminal = Mockito.mockStatic(DeviceIcons.AeTerminalIcon.class)) {
            terminal.when(() -> DeviceIcons.AeTerminalIcon.stack(null, null, true)).thenReturn(original)
                    .thenThrow(new NoClassDefFoundError("optional AE2"));
            assertSame(original, DeviceIcons.icon(station));
            assertNull(DeviceIcons.icon(station));
        }
        var row = new Device(station, DeviceIcons.category(station, null, null, null),
                Access.ALLOWED, true, true, null, null, State.READY, "");
        assertEquals(RtsIcons.Icon.ME_NETWORK, DeviceGrid.placeholderIcon(row));
    }

    @Test void dualButtonPassesThroughTheActualMouseButtonAndOrdinaryButtonsIgnoreRightClick() {
        var bounds = new CommanderBounds(77,24,622,410);
        var pressed = new java.util.ArrayList<Integer>();
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 780, 480, "gtnhrts.dark", k -> {
            k.mouseButton(k.body.top(28).left(80), "A", RtsIcons.Icon.REFRESH, CommanderWidgets.Style.TEXT,
                    "Refresh or inspect", pressed::add);
            k.button(k.body.below(32).top(28).left(80), "B", CommanderWidgets.Style.OUTLINE, () -> pressed.add(9));
        });
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class)) {
            for (var button : screen.getMainPanel().getChildren()) {
                screen.getContext().updateState(button.getArea().x + 6, button.getArea().y + 4, 0);
                screen.onFrameUpdate();
                screen.onMousePressed(0);
                screen.onMousePressed(1);
            }
            assertEquals(List.of(0, 1, 9), pressed);
        } finally {
            screen.getPanelManager().closeAll();
            screen.getPanelManager().dispose();
        }
    }

    @Test void orderAndRecipeTilesRejectReplacementsAndSubRowScrollUntilPainted() {
        for (int width : new int[]{OrderBoard.TILE_WIDTH, 30, 36, 54}) {
            int pitch = width == OrderBoard.TILE_WIDTH ? OrderBoard.TILE_HEIGHT : width;
            var box = new CommanderBounds(12, 44, 444, pitch * 3);
            var bounds = new CommanderBounds(77, 24, 622, 410);
            var items = new java.util.ArrayList<>(IntStream.range(0, 50000).mapToObj(i -> "key-" + i).toList());
            var selected = new AtomicReference<String>();
            var pos = new VirtualGrid.Position();
            int columns = VirtualGrid.columns(box, width);
            var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 780, 480, "gtnhrts.dark",
                    k -> k.root.child(VirtualGrid.items(k, box, items, pos, width, pitch, 22, 3, 1,
                            (icon, value) -> {}, (value, w, h, over) -> {}, (value, mouse) -> selected.set(value))));
            try (var loader = Mockito.mockStatic(Loader.class);
                 var player = Mockito.mockStatic(MCHelper.class);
                 var clock = Mockito.mockStatic(Minecraft.class);
                 var sound = Mockito.mockStatic(Interactable.class)) {
                var grid = (VirtualGrid<?>) screen.getMainPanel().getChildren().get(0);
                assertEquals(columns * 4, grid.getChildren().size());
                var cell = (Widget<?>) grid.getChildren().get(columns);
                var ctx = screen.getContext();
                ctx.updateState(cell.getArea().x + 8, cell.getArea().y + 5, 0);
                screen.onFrameUpdate();
                cell.getBackground().draw(ctx, 0, 0, width, pitch, null);
                screen.onMousePressed(0);
                assertSame(items.get(columns), selected.getAndSet(null));
                items.set(columns, "replacement");
                screen.onFrameUpdate();
                screen.onMousePressed(0);
                assertNull(selected.get());
                cell.getBackground().draw(ctx, 0, 0, width, pitch, null);
                var area = grid.getScrollArea();
                area.getScrollY().scrollTo(area, 1);
                screen.onFrameUpdate();
                screen.onMousePressed(0);
                assertNull(selected.get());
                cell.getBackground().draw(ctx, 0, 0, width, pitch, null);
                screen.onMousePressed(0);
                assertEquals("replacement", selected.get());
                assertEquals(1, pos.offset(columns, pitch));
            } finally {
                screen.getPanelManager().closeAll();
                screen.getPanelManager().dispose();
            }
        }
    }

    @Test void jumpingToTheSameOffscreenChestAgainRevealsItAfterManualScrolling() {
        var ui = new LiquidWidgets();
        var input = ui.registerInput("wa_search", "", "", 60);
        var bounds = new CommanderBounds(77, 24, 622, 410);
        var box = new CommanderBounds(11, 79, 288, 208);
        var layout = DeviceGrid.layout(DeviceBrowser.gridArea(box, false));
        var browser = new DeviceBrowser(true, false);
        var devices = IntStream.range(0, 300).mapToObj(i -> {
            var chest = WorldStation.storage(new BlockPos3(i, 65, 2), "箱子");
            return new Device(chest, Category.CHEST, Access.ALLOWED, true, true, null, null, State.READY, "");
        }).toList();
        int index = 278;
        var target = devices.get(index);
        for (int jump = 0; jump < 2; jump++) {
            browser.locate(target.station().pos);
            browser.prepare(devices, "");
            assertSame(target, browser.selection());
            var screen = CommanderWindow.mount(new GuiScreen(), ui, bounds, 780, 480, "gtnhrts.dark",
                    k -> browser.build(k, box, input, browser.drawer.selected(), true, g -> {}, (g, button) -> {}, null));
            try {
                var grid = screen.getMainPanel().getChildren().stream().filter(DeviceGrid.class::isInstance)
                        .map(DeviceGrid.class::cast).findFirst().orElseThrow();
                int y = index / layout.columns() * layout.pitch() - grid.offset();
                assertTrue(y >= 0 && y + layout.pitch() <= grid.getArea().height, "target must be fully visible");
                var area = grid.getScrollArea();
                area.getScrollY().scrollTo(area, 0);
                grid.remember();
                assertEquals(0, grid.offset());
            } finally {
                screen.getPanelManager().closeAll();
                screen.getPanelManager().dispose();
            }
        }
    }

    @Test void mountedGridReusesVisibleCellsAndClicksOnlyTheLastDrawnAddressAfterScrolling() {
        var bounds = new CommanderBounds(77,24,622,410);
        var box = new CommanderBounds(11,79,600,309);
        var layout = DeviceGrid.layout(box);
        assertEquals(UiDensity.current().station, layout.pitch());
        int pitch = layout.pitch(), cols = layout.columns();
        var tiles = IntStream.range(0, 2001).mapToObj(i -> {
            var chest = WorldStation.storage(new BlockPos3(i,65,2),"箱子");
            var d = new Device(chest,Category.CHEST,Access.ALLOWED,true,true,null,null,State.READY,"");
            return new Group(d.key(),List.of(d));
        }).toList();
        var selected = new AtomicReference<Group>();
        var position = new DeviceGrid.Position();
        position.remember(11 * pitch + 3, cols, pitch);
        var screen = CommanderWindow.mount(new GuiScreen(), new LiquidWidgets(), bounds, 780, 480, "gtnhrts.dark",
                k -> k.root.child(new DeviceGrid(k, box, tiles, position, null, g -> {}, (g, button) -> selected.set(g))));
        try (var loader = Mockito.mockStatic(Loader.class);
             var player = Mockito.mockStatic(MCHelper.class);
             var clock = Mockito.mockStatic(Minecraft.class);
             var sound = Mockito.mockStatic(Interactable.class);
             var drawing = Mockito.mockStatic(CommanderWidgets.class);
             var skin = Mockito.mockStatic(com.gtnhrts.ui.glass.CommanderSkin.class);
             var icons = Mockito.mockStatic(RtsIcons.class)) {
            var grid = (DeviceGrid) screen.getMainPanel().getChildren().get(0);
            assertEquals((box.w() - InventoryLayout.SCROLLBAR) / pitch, cols);
            assertEquals(pitch, grid.getChildren().get(0).getArea().width);
            assertEquals(((box.h() + pitch - 1) / pitch + 1) * cols, grid.getChildren().size());
            var cell = (Widget<?>) grid.getChildren().get(cols + 2);
            assertEquals(1, cell.getChildren().size());
            var layers = cell.getChildren().get(0).getChildren();
            assertEquals(2, layers.size(), "adding the status layer must keep the item display");
            assertInstanceOf(com.cleanroommc.modularui.widgets.ItemDisplayWidget.class, layers.get(0));
            var area = grid.getScrollArea();
            var scroll = area.getScrollY();
            assertEquals(11 * pitch + 3, scroll.getScroll(), "remount must restore the row and sub-row offset");
            scroll.scrollTo(area, 40 * pitch + 7);
            assertEquals(7, grid.getScrollY());
            assertSame(tiles.get(41 * cols + 2), grid.at(cols + 2));
            var ctx = screen.getContext();
            ctx.updateState(cell.getArea().x + 6, cell.getArea().y - 7 + 4, 0);
            screen.onFrameUpdate();
            cell.getBackground().draw(ctx,0,0,pitch,pitch,null);
            screen.onMousePressed(0);
            assertSame(tiles.get(41 * cols + 2), selected.get());
            assertEquals(40 * pitch + 7, position.offset(cols, pitch));
            selected.set(null);
            scroll.scrollTo(area, 40 * pitch + 9);
            screen.onFrameUpdate();
            screen.onMousePressed(0);
            assertNull(selected.get(), "even a partial scroll needs a fresh paint");
            scroll.scrollTo(area, 41 * pitch + 7);
            screen.onFrameUpdate();
            screen.onMousePressed(0);
            assertNull(selected.get(), "a recycled cell must not target a device that has not been painted yet");
            cell.getBackground().draw(ctx,0,0,pitch,pitch,null);
            screen.onMousePressed(0);
            assertSame(tiles.get(42 * cols + 2), selected.get());
            scroll.scrollTo(area,Integer.MAX_VALUE);
            assertEquals(layout.rows(tiles.size()) * pitch - box.h(), scroll.getScroll());
            int last = tiles.size() - 1 - scroll.getScroll() / pitch * cols;
            assertSame(tiles.get(tiles.size() - 1), grid.at(last));
            assertNull(grid.at(last + 1));
        } finally {
            screen.getPanelManager().closeAll();
            screen.getPanelManager().dispose();
        }
    }
}
