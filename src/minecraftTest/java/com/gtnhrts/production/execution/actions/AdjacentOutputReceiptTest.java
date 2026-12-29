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
