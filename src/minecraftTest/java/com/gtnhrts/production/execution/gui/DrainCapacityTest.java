package com.gtnhrts.production.execution.gui;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DrainCapacityTest {
    private static final class Bucket extends Item {
        Bucket() {
            setMaxStackSize(1);
        }
    }

    @Test
    void countsMatchingSpaceAndHonorsItemAndSlotLimits() {
        ItemStack filled = new ItemStack(new Item() {}, 1, 0);
        filled.setTagCompound(new NBTTagCompound());
        filled.getTagCompound().setInteger("amount", 1000);
        ItemStack group = filled.copy();
        group.stackSize = 60;
        assertEquals(4, FluidGuiHelper.filledRoom(group, filled, 64));
        assertEquals(1, FluidGuiHelper.filledRoom(group, filled, 61));
        assertEquals(0, FluidGuiHelper.filledRoom(group, filled, 60));
        group.getTagCompound().setInteger("amount", 200);
        assertEquals(0, FluidGuiHelper.filledRoom(group, filled, 64));
        ItemStack bucket = new ItemStack(new Bucket(), 1, 0);
        assertEquals(1, FluidGuiHelper.filledRoom(null, bucket, 64));
        assertEquals(0, FluidGuiHelper.filledRoom(bucket, bucket, 64));
    }
}
