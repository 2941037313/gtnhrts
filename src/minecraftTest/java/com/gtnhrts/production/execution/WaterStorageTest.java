package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class WaterStorageTest {
    @Test
    void emptyHotbarCannotServeAsReservoirScratchSpace() {
        ItemStack[] inventory = new ItemStack[40];
        Arrays.fill(inventory, 9, 36, new ItemStack(new Item() {}, 1, 0));
        assertEquals(0, StorageCapacity.countFreeBackpackSlots(inventory));
        inventory[35] = null;
        assertEquals(1, StorageCapacity.countFreeBackpackSlots(inventory));
    }

    @Test
    void storedWaterCellsWillNotBePrefetchedForLaterStages() {
        assertTrue(ProductionJob.fetchOnlyForCurrentStage(ItemKey.fluid("water")));
        assertTrue(ProductionJob.fetchOnlyForCurrentStage(ItemKey.of("IC2:itemFluidCell#fluid=water")));
        assertTrue(ProductionJob.fetchOnlyForCurrentStage(ItemKey.of("IC2:itemCellEmpty", 1)));
        assertFalse(ProductionJob.fetchOnlyForCurrentStage(ItemKey.of("IC2:itemFluidCell#fluid=oil")));
        assertFalse(ProductionJob.fetchOnlyForCurrentStage(ItemKey.of("IC2:itemFluidCell")));
    }
}
