package com.gtnhrts.production.execution.gui;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CursorProtectionTest {
    private final InventoryPlayer inventory = new InventoryPlayer(null);
    private final ContainerChest box = new ContainerChest(inventory, new InventoryBasic("box", false, 27));
    private final Item item = new Item();

    @Test void aDrainedCellWithAnEmptyTagGoesBackToAFreeSlotBeforeMerging() {
        var held = new ItemStack(new net.minecraftforge.fluids.ItemFluidContainer(0, 1000));
        held.setTagCompound(new NBTTagCompound());
        var stack = held.copy();
        stack.stackSize = 4;
        inventory.mainInventory[9] = stack;
        assertEquals(10, GuiClickDriver.cursorDestination(box, held).getSlotIndex());
        assertEquals(4, stack.stackSize);
        assertEquals(1, held.stackSize);
    }

    @Test void fullBackpackDoesNotUseFreeHotbarOrThrowItemsOutsideTheWindow() {
        for (int i = 9; i < 36; i++) inventory.mainInventory[i] = new ItemStack(item, 64);
        var held = new ItemStack(item);
        inventory.setItemStack(held);
        assertNull(GuiClickDriver.cursorDestination(box, held));
        var driver = new GuiClickDriver();
        assertThrows(IllegalArgumentException.class, () -> driver.enqueueLeftClick(box, -999));
        assertTrue(driver.isIdle());
        assertSame(held, inventory.getItemStack());
    }

    @Test void virtualWindowHasNoAuthorityToCloseTheRealInventoryOrDiscardItsCursor() {
        // A vanilla close touches the player and drops a carried stack. The local mirror has no such rights.
        assertDoesNotThrow(() -> new com.gtnhrts.ui.planner.RtsDummyContainer().onContainerClosed(null));
    }

    @Test void mergeRequiresMatchingTagAndRealMainInventorySlot() {
        ItemStack held = new ItemStack(item);
        inventory.mainInventory[0] = held.copy();
        inventory.mainInventory[15] = held.copy();
        inventory.mainInventory[15].setTagCompound(new NBTTagCompound());
        inventory.mainInventory[15].getTagCompound().setInteger("variant", 7);
        assertEquals(9, GuiClickDriver.cursorDestination(box, held).getSlotIndex());
        inventory.mainInventory[32] = held.copy();
        assertEquals(32, GuiClickDriver.cursorDestination(box, held).getSlotIndex());
    }
}
