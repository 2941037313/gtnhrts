package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import java.util.List;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdjacentOutputReceiptTest {
    @Test void tankBranchesSubtractOriginalStockAndStopAfterActualReceipts() {
        var left = new com.gtnhrts.production.execution.ActiveMachineRun.OutputTank(new BlockPos3(0, 64, 1), null, 7000);
        var right = new com.gtnhrts.production.execution.ActiveMachineRun.OutputTank(new BlockPos3(0, 64, 2), null, 9000);
        assertEquals(3000, left.available(10000, 6000));
        assertEquals(3000, right.available(14000, 6000 - 3000));
        assertEquals(4000, right.available(14000, 6000 - 2000));
        assertEquals(0, right.available(-1, 6000));
        assertEquals(0, left.available(9000, 0));
    }

    @Test void missingFieldsDoNotBecomeZeroAndSplitFluidCompartmentAmountsAreSummed() {
        var water = ItemKey.fluid("water");
        var absent = new com.gtnhrts.world.WorkshopObservations.Contents("WAILA", 20, List.of(), false, null);
        var empty = new com.gtnhrts.world.WorkshopObservations.Contents("MTEGUI", 21, List.of(), true, 16000);
        assertEquals(-1, StationRead.amount(absent, water));
        assertEquals(0, StationRead.amount(empty, water));
        var rows = new com.gtnhrts.world.WorkshopObservations.Contents("WAILA", 23, List.of(
                new com.gtnhrts.world.MachineReading.Content(water, 720, 1000),
                new com.gtnhrts.world.MachineReading.Content(water, 1000, 1000)), false, null);
        assertEquals(1720, StationRead.amount(rows, water));
        assertEquals(-1, StationRead.amount(rows, ItemKey.fluid("oxygen")));
    }

    @Test void cellDeliveryRequiresTheSameFillVolumeEvenWhenTheCellItemIsIdentical() {
        var cell = new ItemStack(new Item(), 1);
        cell.setTagCompound(new NBTTagCompound());
        cell.getTagCompound().setInteger("amount", 1000);
        var partial = cell.copy();
        partial.getTagCompound().setInteger("amount", 720);
        var player = new InventoryPlayer(null);
        player.mainInventory[0] = partial;
        assertEquals(0, MachineTransfer.carried(player, cell));
        player.mainInventory[1] = cell.copy();
        assertEquals(1, MachineTransfer.carried(player, cell));
    }

    @Test void matchingPhysicalWindowExactTagAndBothDeltasAreRequired() {
        var inventory = new InventoryPlayer(null);
        var chest = new InventoryBasic("output", false, 27);
        var open = new ContainerChest(inventory, chest);
        open.windowId = 6;
        Slot source = open.getSlot(0), player = open.getSlot(27);
        var key = ItemKey.of("test:gear");
        var box = new BlockPos3(2, 69, 4);
        var stack = new ItemStack(new Item(), 17);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setInteger("id", 8);
        chest.setInventorySlotContents(0, stack);
        var outputs = List.of(source);
        var bag = List.of(player);
        var receipt = new AdjacentOutput.Pickup(open, box, key, source, outputs, bag, 4, inventory);
        var gain = stack.copy();
        gain.stackSize = 4;
        inventory.setInventorySlotContents(9, gain);
        assertEquals(0, receipt.received(open, box, outputs, inventory));
        stack.stackSize = 13;
        assertEquals(4, receipt.received(open, box, outputs, inventory));
        gain.getTagCompound().setInteger("id", 2);
        assertEquals(0, receipt.received(open, box, outputs, inventory));
        gain.getTagCompound().setInteger("id", 8);
        gain.stackSize = 5;
        assertEquals(-1, receipt.received(open, box, outputs, inventory));
        gain.stackSize = 4;
        var reused = new ContainerChest(inventory, chest);
        reused.windowId = open.windowId;
        assertEquals(-1, receipt.received(reused, box, outputs, inventory));
        assertEquals(-1, receipt.received(open, box.up(), outputs, inventory));
    }
}
