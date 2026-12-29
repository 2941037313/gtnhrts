package com.gtnhrts.production.execution;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProductionInventoryTest {
    @Test
    void backhandOffhandIsNotAFreeOrAccessibleSlot() {
        ItemStack[] inventory = new ItemStack[37];
        assertEquals(36, ProductionInventory.slots(inventory).size());
        assertEquals(36, ProductionInventory.countFree(inventory, 0));
        assertEquals(27, ProductionInventory.freeBackpackSlots(inventory));
        Arrays.fill(inventory, 0, 36, new ItemStack(new Item() {}, 1, 0));
        assertEquals(0, ProductionInventory.countFree(inventory, 0));
        assertEquals(0, ProductionInventory.freeBackpackSlots(inventory));
        inventory[36] = new ItemStack(new Item() {}, 1, 0);
        assertEquals(-1, ProductionInventory.slots(inventory).indexOf(inventory[36]));
    }

    @Test
    void shortAndVanillaInventoriesKeepTheirActualSizes() {
        for (int size : new int[] {0, 5, 9, 12, 36}) {
            ItemStack[] inventory = new ItemStack[size];
            assertEquals(size, ProductionInventory.slots(inventory).size());
            assertEquals(size, ProductionInventory.countFree(inventory, 0));
            assertEquals(Math.max(0, size - 9), ProductionInventory.freeBackpackSlots(inventory));
        }
    }
}
