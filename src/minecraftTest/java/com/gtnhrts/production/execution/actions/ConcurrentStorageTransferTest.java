package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConcurrentStorageTransferTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private final InventoryBasic chest = new InventoryBasic("output", false, 27);
    private final ContainerChest window = new ContainerChest(bag, chest);
    private final List<Slot> storage = IntStream.range(0, 27).mapToObj(window::getSlot).toList();
    private final List<Slot> players = IntStream.range(27, 63).mapToObj(window::getSlot).toList();
    private final Item item = new Item();
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final ClickReceipts receipts = ClickReceipts.live();
    private short id;

    @BeforeEach void start() {
        receipts.reset();
        mc.thePlayer = player;
        player.inventory = bag;
        player.openContainer = window;
        window.windowId = 7;
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int slot = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            var result = window.slotClick(slot, button, mode, player);
            receipts.sent(link, 7, slot, button, mode, ++id);
            return result;
        });
        ClickReceipts.enterDispatch();
    }

    @AfterEach void finish() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
    }

    private void settle(StorageTransferBalance move, boolean deposit) {
        for (int tick = 0; !clicks.isIdle() && tick < 80; tick++) {
            short start = id;
            move.dispatch(mc, clicks, deposit);
            if (start == id) continue;
            while (start != id) receipts.confirmed(link, 7, ++start, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
        }
        assertTrue(clicks.isIdle());
        assertNull(bag.getItemStack());
    }

    @Test void hopperEmptiesDepositBeforeTheNextActionTick() {
        var stack = new ItemStack(item, 12);
        bag.setInventorySlotContents(9, stack);
        var move = new StorageTransferBalance(window, chest, stack, 12, players, storage);
        clicks.enqueueShiftClick(window, 27);
        settle(move, true);
        assertEquals(12, chest.getStackInSlot(0).stackSize);
        chest.setInventorySlotContents(0, null);
        assertEquals(12, move.moved(window, chest, players, storage, false));
        assertEquals(-1, move.moved(window, new Object(), players, storage, false));
        assertEquals(-1, move.moved(window, chest, players, storage, true));
        bag.setInventorySlotContents(9, new ItemStack(item, 1));
        assertEquals(-1, move.moved(window, chest, players, storage, false));
    }

    @Test void lostAckCannotBeHiddenByThePipe() {
        var stack = new ItemStack(item, 8);
        bag.setInventorySlotContents(9, stack);
        var move = new StorageTransferBalance(window, chest, stack, 8, players, storage);
        clicks.enqueueShiftClick(window, 27);
        move.dispatch(mc, clicks, true);
        receipts.reset();
        chest.setInventorySlotContents(0, null);
        assertEquals(-1, move.moved(window, chest, players, storage, false));
    }

    @Test void severalClicksLeaveTheBaselineAndExtraProductsWhileOnlyTheActualPickupIsCredited() {
        for (int take : new int[]{3, 8, 10}) {
            bag.setInventorySlotContents(9, null);
            var stack = new ItemStack(item, 13);
            chest.setInventorySlotContents(0, stack);
            var move = new StorageTransferBalance(window, chest, stack, take, storage, players);
            var src = window.getSlot(0);
            var dst = window.getSlot(27);
            int allowed = AdjacentOutput.available(13, 2, take + 5, 5);
            assertEquals(take, OutputPickup.amount(src, dst, allowed));
            OutputPickup.enqueue(clicks, window, src, dst, take, false);
            settle(move, false);
            assertEquals(13 - take, src.getStack().stackSize);
            assertEquals(take, dst.getStack().stackSize);
            src.getStack().stackSize += 7; // pipe replenishment
            dst.getStack().stackSize++; // magnetic pickup
            assertEquals(take, move.moved(window, chest, storage, players, false));
            dst.getStack().stackSize -= 2;
            assertEquals(-1, move.moved(window, chest, storage, players, false));
        }
    }

    @SuppressWarnings("unchecked")
    @Test void outputOnlySlotsCanGiveHalfButMustNeverAcceptSplitLeftovers() {
        Slot source = new Slot(chest, 0, 0, 0) {
            @Override public boolean isItemValid(ItemStack stack) { return false; }
        };
        source.slotNumber = 0;
        window.inventorySlots.set(0, source);
        var stack = new ItemStack(item, 9);
        source.putStack(stack);
        var destination = window.getSlot(27);
        assertEquals(0, OutputPickup.amount(source, destination, 4));
        assertThrows(ClickReceipts.Hold.class, () -> OutputPickup.enqueue(clicks, window, source, destination, 4, true));
        assertEquals(5, OutputPickup.amount(source, destination, 6));
        var move = new StorageTransferBalance(window, chest, stack, 5, storage, players);
        OutputPickup.enqueue(clicks, window, source, destination, 5, true);
        settle(move, false);
        assertEquals(4, source.getStack().stackSize);
        assertEquals(5, destination.getStack().stackSize);
    }
}
