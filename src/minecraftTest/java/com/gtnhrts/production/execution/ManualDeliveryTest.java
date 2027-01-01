package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityChest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManualDeliveryTest {
    @Test void acceptedManualMovesSurviveCloseAndRejectedOrUnrelatedClicksNeverSatisfyRecovery() {
        exercise(new TileEntityChest());
    }

    @Test void terminalHopperCountsAPlayersAcceptedTransferFromItsFiveSyncedSlots() {
        exercise(new net.minecraft.tileentity.TileEntityHopper());
    }

    @Test void syncedModdedStorageRequiresTheSameAcceptedTwoSidedTransfer() {
        var iron = mock(IronChest.class);
        when(iron.getSizeInventory()).thenReturn(27);
        exercise(iron);
    }

    abstract static class IronChest extends net.minecraft.tileentity.TileEntity implements net.minecraft.inventory.IInventory {}

    private void exercise(net.minecraft.tileentity.TileEntity tile) {
        var observer = new ManualDelivery();
        var mc = mock(Minecraft.class);
        var link = mock(NetHandlerPlayClient.class);
        when(mc.getNetHandler()).thenReturn(link);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        var bag = mc.thePlayer.inventory = new InventoryPlayer(mc.thePlayer);
        boolean hopper = tile instanceof net.minecraft.tileentity.TileEntityHopper;
        int size = hopper ? 5 : 27;
        var chest = new InventoryBasic("chest", false, size);
        Container moves = hopper ? new net.minecraft.inventory.ContainerHopper(bag, chest) : new ContainerChest(bag, chest);
        Container window = moves;
        if (tile instanceof IronChest iron) {
            when(iron.getStackInSlot(anyInt())).thenAnswer(call -> chest.getStackInSlot(call.getArgument(0)));
            // A mod can expose its own Container with slots backed by the clicked tile.
            window = new Container() {
                {
                    for (int i = 0; i < 27; i++) addSlotToContainer(new Slot(iron, i, 0, 0));
                    for (int i = 0; i < 36; i++) addSlotToContainer(new Slot(bag, (i + 9) % 36, 0, 0));
                }
                @Override public boolean canInteractWith(net.minecraft.entity.player.EntityPlayer player) { return true; }
            };
        }
        window.windowId = 42;
        mc.thePlayer.openContainer = window;
        var pos = new BlockPos3(5, 63, 5);
        when(mc.theWorld.blockExists(5, 63, 5)).thenReturn(true);
        if (hopper) when(mc.theWorld.blockExists(5, 62, 5)).thenReturn(true);
        when(mc.theWorld.getTileEntity(5, 63, 5)).thenReturn(tile);
        var access = mock(StorageAccessConfig.class);
        var stack = new ItemStack(new Item(), 20, 123);
        var key = ItemKeyAdapter.fromStack(stack);
        var order = new JobRecoveryManager.RecoverySnapshot(key, 20, 0, false, List.of(), 1, Map.of(), Map.of())
                .withDeliveries(List.of(new JobRecoveryManager.Delivery(key, 20, 20, "plate")));
        var original = order.pendingDeliveries.get(0);
        bag.setInventorySlotContents(9, stack.copy());
        chest.setInventorySlotContents(0, stack.copy());
        try (var games = mockStatic(Minecraft.class); var windows = mockStatic(HeadlessContainerHelper.class);
                var controls = mockStatic(InputOverrideHandler.class); var permission = mockStatic(StorageAccessConfig.class)) {
            games.when(Minecraft::getMinecraft).thenReturn(mc);
            windows.when(() -> HeadlessContainerHelper.isPlayerOwnedWindow(mc)).thenReturn(true);
            controls.when(() -> InputOverrideHandler.getPlayerFeet(mc.thePlayer)).thenReturn(pos);
            permission.when(StorageAccessConfig::get).thenReturn(access);
            when(access.isStorageReadable(pos, pos, key)).thenReturn(true);
            when(access.isStorageWritable(pos, pos)).thenReturn(true);
            observer.opened(mc, window, order);
            assertFalse(observer.observing()); // no player use
            observer.requested(pos);
            observer.opened(mc, window, order);
            assertSame(order, observer.tick(mc, order));
            observer.sent(link, 42, (short) 1);
            assertFalse(observer.awaiting()); // no initial S30 yet
            ChestWindowSync.applied(window, 42, window.inventorySlots.size());
            assertSame(order, observer.tick(mc, order));
            assertEquals(20, original.missing(0, p -> true)); // preexisting stock
            moves.slotClick(size, 0, 1, mc.thePlayer);
            observer.sent(link, 42, (short) 2);
            observer.confirmed(new Object(), 42, (short) 2, true);
            observer.confirmed(link, 43, (short) 2, true);
            assertSame(order, observer.tick(mc, order));
            assertTrue(observer.awaiting());
            assertTrue(observer.awaiting(key));
            var copper = ItemKey.of("test:copper");
            assertFalse(observer.awaiting(copper));
            var pause = new PausedReceipts(observer::awaiting);
            pause.watchPlanned(key, k -> 0);
            pause.watchPlanned(copper, k -> 0);
            assertEquals(Map.of(copper, 6), pause.additions(k -> 6, Map.of()));
            // 另一台机器先收货并刷新了本单存档，当前箱子的点击仍在等服务端回复。
            var latest = order.checkpoint(false, List.of(pos), 2L);
            assertSame(latest, observer.tick(mc, latest));
            assertTrue(observer.awaiting(key));
            observer.confirmed(link, 42, (short) 2, true);
            mc.thePlayer.openContainer = null;
            var stored = observer.tick(mc, latest);
            assertNotSame(latest, stored);
            assertEquals(List.of(pos), stored.inFlightMachines);
            var receipt = stored.pendingDeliveries.get(0);
            assertEquals(0, receipt.missing(0, p -> ManualDelivery.permitted(mc, p, key)));
            when(access.isStorageWritable(pos, pos)).thenReturn(false);
            assertEquals(20, receipt.missing(0, p -> ManualDelivery.permitted(mc, p, key)));
            when(access.isStorageWritable(pos, pos)).thenReturn(true);
            mc.thePlayer.openContainer = window;
            observer.requested(pos);
            observer.opened(mc, window, stored);
            observer.tick(mc, stored);
            moves.slotClick(0, 0, 1, mc.thePlayer);
            observer.sent(link, 42, (short) 3);
            observer.confirmed(link, 42, (short) 3, true);
            var returned = observer.tick(mc, stored);
            assertEquals(original, returned.pendingDeliveries.get(0));
            moves.slotClick(size + 35, 0, 1, mc.thePlayer);
            observer.sent(link, 42, (short) 4);
            observer.confirmed(link, 42, (short) 4, false);
            assertSame(returned, observer.tick(mc, returned));
            assertFalse(observer.observing());
        }
    }
}
