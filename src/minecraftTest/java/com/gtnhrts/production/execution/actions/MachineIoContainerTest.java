package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.LinePortInventory.PendingMove;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.lines.MachineIoProgress;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge.LineExecutionPolicy;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.InventoryLargeChest;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityHopper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MachineIoContainerTest {
    private static final ItemKey KEY = ItemKey.of("test:dust", 0, "粉");

    @Test
    void unrelatedPlayerGainsDoNotSettleAPortThenMatchingReceiptCountsOnce() {
        var player = new InventoryPlayer(null);
        var chest = new InventoryBasic("output", false, 27);
        var window = new ContainerChest(player, chest);
        var dust = new Item();
        chest.setInventorySlotContents(0, new ItemStack(dust, 23));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        var transfer = new StorageTransferBalance(window, chest, chest.getStackInSlot(0), 7,
                slots.storageSlots, slots.playerSlots);
        var receipt = new PendingMove(window, KEY, 0, 7);
        player.mainInventory[9] = new ItemStack(dust, 7);
        assertEquals(0, receipt.confirmed(7, transfer.moved(window, chest,
                slots.storageSlots, slots.playerSlots, false), 1, false));
        chest.getStackInSlot(0).stackSize = 16;
        assertEquals(7, receipt.confirmed(7, transfer.moved(window, chest,
                slots.storageSlots, slots.playerSlots, false), 1, false));
        window.windowId++;
        assertEquals(0, receipt.confirmed(7, transfer.moved(window, chest,
                slots.storageSlots, slots.playerSlots, false), 1, false));
    }

    @Test
    void doubleChestKeepsAllFiftyFourSlotsSeparateFromPlayerInventory() {
        InventoryPlayer player = new InventoryPlayer(null);
        InventoryBasic left = new InventoryBasic("left", false, 27);
        InventoryBasic right = new InventoryBasic("right", false, 27);
        Item item = new Item();
        right.setInventorySlotContents(26, new ItemStack(item, 50));
        player.setInventorySlotContents(0, new ItemStack(item, 32));
        ContainerChest window = new ContainerChest(player, new InventoryLargeChest("double", left, right));
        ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(window, null, null);
        assertEquals(54, slots.storageSlots.size());
        assertEquals(36, slots.playerSlots.size());
        Slot dst = LinePortInventory.findDestinationSlot(slots.storageSlots, player.mainInventory[0]);
        assertNotNull(dst);
        assertEquals(53, dst.getSlotIndex());
        assertEquals(14, LinePortInventory.freeSpace(dst, player.mainInventory[0]));
    }

    @Test
    void hopperDrainingOneSlotDoesNotSplitEveryIncomingStack() {
        Item item = new Item();
        ItemStack stack = new ItemStack(item, 64);
        InventoryBasic box = new InventoryBasic("input", false, 3);
        Slot draining = new Slot(box, 0, 0, 0);
        Slot empty = new Slot(box, 1, 0, 0);
        Slot partial = new Slot(box, 2, 0, 0);
        List<Slot> slots = List.of(draining, empty, partial);
        box.setInventorySlotContents(0, new ItemStack(item, 63));
        box.setInventorySlotContents(2, new ItemStack(item, 32));
        assertSame(empty, LinePortInventory.findDestinationSlot(slots, stack, 64));
        assertSame(partial, LinePortInventory.findDestinationSlot(slots, stack, 32));
        assertSame(draining, LinePortInventory.findDestinationSlot(slots, stack, 1));
        box.setInventorySlotContents(1, new ItemStack(new Item(), 1));
        assertSame(partial, LinePortInventory.findDestinationSlot(slots, stack, 64));
        assertSame(draining, LinePortInventory.findDestinationSlot(slots, stack));
    }

    @Test
    void rejectedWritesAndLimitedSlotsKeepTheRemainderForAnotherTrip() {
        Item item = new Item();
        ItemStack stack = new ItemStack(item, 64);
        InventoryBasic box = new InventoryBasic("filtered", false, 2);
        Slot filtered = new Slot(box, 0, 0, 0) {
            @Override public boolean isItemValid(ItemStack st) { return false; }
        };
        Slot small = new Slot(box, 1, 0, 0) {
            @Override public int getSlotStackLimit() { return 16; }
        };
        box.setInventorySlotContents(1, new ItemStack(item, 15));
        assertSame(small, LinePortInventory.findDestinationSlot(List.of(filtered, small), stack));
        assertEquals(1, LinePortInventory.freeSpace(small, stack));
        box.setInventorySlotContents(1, new ItemStack(item, 16));
        assertNull(LinePortInventory.findDestinationSlot(List.of(filtered, small), stack));
        assertEquals(0, new PendingMove(null, KEY, 64, 16).delivered(64));
        assertEquals(3, new PendingMove(null, KEY, 64, 16).delivered(61));
    }

    @Test
    void vanillaHopperCanDeliverTwoStacksInSmallWavesWithoutTakingOldStock() {
        InventoryBasic chest = new InventoryBasic("output", false, 27);
        Item ingot = new Item();
        int before = 8;
        chest.setInventorySlotContents(0, new ItemStack(ingot, before));
        int received = 0;
        for (int i = 1; i <= 128; i++) {
            assertNull(TileEntityHopper.func_145889_a(chest, new ItemStack(ingot), -1));
            if (i % 73 != 0 && i != 128) continue;
            int live = count(chest);
            int take = LineExecutionPolicy.computeClampableHarvest(
                    ProductionLine.Mode.SINGLE_MACHINE_PROXY, 128 - received, live, before);
            for (int slot = 0; slot < chest.getSizeInventory() && take > 0; slot++) {
                ItemStack moved = chest.decrStackSize(slot, take);
                if (moved != null) {
                    received += moved.stackSize;
                    take -= moved.stackSize;
                }
            }
            assertEquals(before, count(chest));
            assertEquals(i, received);
        }
        assertEquals(128, received);
    }

    private static int count(InventoryBasic chest) {
        int count = 0;
        for (int i = 0; i < chest.getSizeInventory(); i++) {
            ItemStack stack = chest.getStackInSlot(i);
            if (stack != null) count += stack.stackSize;
        }
        return count;
    }

    @Test
    void immediateExtractionByHopperDoesNotMakeTheSameInputsDueAgain() {
        InventoryPlayer player = new InventoryPlayer(null);
        InventoryBasic box = new InventoryBasic("input", false, 27);
        ContainerChest window = new ContainerChest(player, box);
        Item item = new Item();
        player.setInventorySlotContents(0, new ItemStack(item, 64));
        PendingMove move = new PendingMove(window, KEY, player.mainInventory[0].stackSize, 32);
        box.setInventorySlotContents(0, player.decrStackSize(0, 32));
        box.decrStackSize(0, 32);
        assertNull(box.getStackInSlot(0));
        assertEquals(32, move.delivered(player.mainInventory[0].stackSize));
        MachineIoProgress.OutputWindow take = new MachineIoProgress.OutputWindow(32, 16);
        assertEquals(0, take.received(32));
        assertEquals(5, take.received(37));
        assertEquals(11, take.received(64));
    }
}
