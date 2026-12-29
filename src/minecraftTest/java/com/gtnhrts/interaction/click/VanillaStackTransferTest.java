package com.gtnhrts.interaction.click;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class VanillaStackTransferTest {
    @ParameterizedTest
    @CsvSource({
            "64,0,23,true,7", "63,0,23,true,7", "64,0,17,true,5",
            "64,0,23,false,11", "63,0,23,false,11", "64,0,17,false,17",
            "64,0,32,false,2", "63,0,32,false,2", "64,20,44,false,3"
    })
    void eachPredictionMatchesVanilla(int source, int target, int amount, boolean reversible, int clicks) {
        var player = mock(EntityPlayer.class);
        var bag = player.inventory = new InventoryPlayer(player);
        var chest = new InventoryBasic("cells", false, 9);
        var window = new ContainerChest(bag, chest);
        var sample = new ItemStack(new Item(), source);
        sample.setTagCompound(new NBTTagCompound());
        sample.getTagCompound().setInteger("amount", 144);
        chest.setInventorySlotContents(0, sample.copy());
        if (target > 0) bag.setInventorySlotContents(9, sample.splitStack(target));
        var plan = StackTransferPlan.shortest(source, target, amount, 64, 64, reversible);
        assertEquals(clicks, plan.size());
        assertEquals(amount == 44 ? 0 : 1, plan.get(0).button());
        for (var step : plan) {
            assertEquals(step.source(), count(window.getSlot(0).getStack(), sample));
            assertEquals(step.target(), count(window.getSlot(9).getStack(), sample));
            assertEquals(step.cursor(), count(bag.getItemStack(), sample));
            if (!reversible) {
                assertTrue(step.fromSource() || step.cursor() > 0);
                assertTrue(step.target() <= target + amount);
            }
            window.slotClick(step.fromSource() ? 0 : 9, step.button(), 0, player);
        }
        assertEquals(source - amount, count(window.getSlot(0).getStack(), sample));
        assertEquals(target + amount, count(window.getSlot(9).getStack(), sample));
        assertNull(bag.getItemStack());
    }

    private static int count(ItemStack stack, ItemStack sample) {
        if (stack == null) return 0;
        assertTrue(stack.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(stack, sample));
        return stack.stackSize;
    }
}
