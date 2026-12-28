package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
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

    @Test void batchMustLandInOneRealSlotAndWaitForItsLastCursorUpdate() {
        var sample = new ItemStack(item, 1);
        inventory.mainInventory[9] = new ItemStack(item, 60);
        assertEquals(10, GuiClickDriver.cursorDestination(box, sample, 16).getSlotIndex());
        assertEquals(9, GuiClickDriver.cursorDestination(box, sample, 4).getSlotIndex());
        for (int i = 10; i < 36; i++) inventory.mainInventory[i] = new ItemStack(item, 64);
        assertNull(GuiClickDriver.cursorDestination(box, sample, 16));
        var transfer = new com.gtnhrts.compat.UnifiedStorageBridge.Ae2Transfer(sample, 16, 16, true);
        assertFalse(transfer.cursorReady(new ItemStack(item, 1)));
        assertFalse(transfer.cursorReady(new ItemStack(item, 15)));
        assertTrue(transfer.cursorReady(new ItemStack(item, 16)));
        assertThrows(ClickReceipts.Hold.class, () -> transfer.cursorReady(new ItemStack(item, 17)));
        var different = new ItemStack(item, 16);
        different.setStackDisplayName("different");
        assertThrows(ClickReceipts.Hold.class, () -> transfer.cursorReady(different));
        var split = new com.gtnhrts.compat.UnifiedStorageBridge.Ae2Transfer(sample, 1, 32, true);
        assertTrue(split.cursorReady(new ItemStack(item, 20)));
        var shift = new com.gtnhrts.compat.UnifiedStorageBridge.Ae2Transfer(sample, 1, 64, false);
        assertThrows(ClickReceipts.Hold.class, () -> shift.cursorReady(new ItemStack(item, 32)));
    }

    @Test void ae2EmptyCellsMayArriveWithOrWithoutAnEmptyTag() {
        var plain = new ItemStack(new net.minecraftforge.fluids.ItemFluidContainer(0, 1000));
        var tagged = plain.copy();
        tagged.setTagCompound(new NBTTagCompound());
        tagged.stackSize = 7;
        var seven = new com.gtnhrts.compat.UnifiedStorageBridge.Ae2Transfer(plain, 7, 7, true);
        assertTrue(seven.cursorReady(tagged));
        var one = new com.gtnhrts.compat.UnifiedStorageBridge.Ae2Transfer(tagged, 1, 1, true);
        assertTrue(one.cursorReady(plain));
        tagged.getTagCompound().setString("FluidName", "oil");
        assertThrows(ClickReceipts.Hold.class, () -> seven.cursorReady(tagged));
    }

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
