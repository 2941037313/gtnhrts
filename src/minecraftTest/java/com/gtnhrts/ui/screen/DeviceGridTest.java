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
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class DeviceGridTest {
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
            assertTrue(cols >= 18);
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
