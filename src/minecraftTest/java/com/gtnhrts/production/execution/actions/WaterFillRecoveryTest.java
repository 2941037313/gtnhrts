package com.gtnhrts.production.execution.actions;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WaterFillRecoveryTest {
    @Test
    void resumeOnlyOwesTheUnfilledAmountEvenWhenEarlierWaterWasStored() {
        int remaining = WaterFillAction.remainingOutput(49000, 13000);
        assertEquals(36000, remaining);
        assertEquals(6000, WaterFillAction.remainingOutput(remaining, 30000));
        assertEquals(36, WaterFillAction.remainingOutput(49, 13));
        assertEquals(0, WaterFillAction.remainingOutput(1000, 4000));
        assertEquals(1000, WaterFillAction.remainingOutput(1000, 0));
    }

    @Test
    void waterStacksMustMatchExactlyAndFitEntirelyInTheDestination() {
        Item cell = new Item() {};
        ItemStack group = new ItemStack(cell, 36, 0);
        group.setTagCompound(new NBTTagCompound());
        group.getTagCompound().setString("fluid", "water");
        group.getTagCompound().setInteger("amount", 1000);
        ItemStack single = group.copy();
        single.stackSize = 1;
        assertTrue(WaterFillAction.canMergeFilled(group, single, 64));
        assertFalse(WaterFillAction.canMergeFilled(group, single, 36));
        single.stackSize = 29;
        assertFalse(WaterFillAction.canMergeFilled(group, single, 64));
        single.stackSize = 1;
        single.getTagCompound().setInteger("amount", 500);
        assertFalse(WaterFillAction.canMergeFilled(group, single, 64));
        single.getTagCompound().setInteger("amount", 1000);
        single.getTagCompound().setString("fluid", "oil");
        assertFalse(WaterFillAction.canMergeFilled(group, single, 64));
        assertFalse(WaterFillAction.canMergeFilled(null, single, 64));
    }
}
