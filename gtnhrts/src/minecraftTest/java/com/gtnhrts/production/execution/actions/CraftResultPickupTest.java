package com.gtnhrts.production.execution.actions;

import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CraftResultPickupTest {
    private final InventoryBasic inventory = new InventoryBasic("box", false, 4);
    private final Slot left = new Slot(inventory, 0, 0, 0);
    private final Slot right = new Slot(inventory, 1, 0, 0);
    private final Slot empty = new Slot(inventory, 2, 0, 0);
    private final Item item = new Item();

    @Test
    void adjacentChestCanTakeAllOrOnlyPartOfTheOrder() {
        var output = new ItemStack(item, 1);
        assertFalse(CraftResultPickup.mayRefillStorage(List.of(), output));
        assertFalse(CraftResultPickup.mayRefillStorage(List.of(empty), output));
        left.putStack(new ItemStack(new Item(), 7));
        assertFalse(CraftResultPickup.mayRefillStorage(List.of(left), output));
        for (int initial : new int[]{7, 63, 64}) {
            left.putStack(new ItemStack(item, initial));
            assertTrue(CraftResultPickup.mayRefillStorage(List.of(left), output));
            assertEquals(initial, left.getStack().stackSize);
        }
    }

    @Test
    void distinctSubtypesAndTagsDoNotRedirectShiftClicks() {
        var subtype = new Item() {{ setHasSubtypes(true); }};
        var output = new ItemStack(subtype, 1, 2);
        left.putStack(new ItemStack(subtype, 7, 3));
        assertFalse(CraftResultPickup.mayRefillStorage(List.of(left), output));
        var tagged = output.copy();
        tagged.setTagCompound(new NBTTagCompound());
        tagged.getTagCompound().setInteger("mode", 1);
        right.putStack(tagged);
        assertFalse(CraftResultPickup.mayRefillStorage(List.of(right), output));
        assertTrue(CraftResultPickup.mayRefillStorage(List.of(right), tagged.copy()));
        assertEquals(List.of(empty), CraftResultPickup.destinations(List.of(left, right, empty), output));
    }

    @Test
    void preflightSplitBatchWithoutTakingOrDroppingAnyItems() {
        var output = new ItemStack(item, 4);
        left.putStack(new ItemStack(item, 62));
        right.putStack(new ItemStack(item, 62));
        assertEquals(List.of(left, right), CraftResultPickup.destinations(List.of(empty, left, right), output));
        right.putStack(new ItemStack(item, 63));
        assertTrue(CraftResultPickup.destinations(List.of(left, right), output).isEmpty());
        assertEquals(List.of(left, right, empty), CraftResultPickup.destinations(List.of(empty, left, right), output));
        assertEquals(62, left.getStack().stackSize);
        assertEquals(63, right.getStack().stackSize);
        assertEquals(4, output.stackSize);
        assertNull(empty.getStack());
    }

    @Test
    void aNewPreviewAfterMaterialsWereConsumedDoesNotPermitReplayingThePreviousClick() {
        var grid = List.of(left, right, empty);
        left.putStack(new ItemStack(item, 2));
        right.putStack(new ItemStack(item, 2));
        int before = CraftResultPickup.gridItems(grid);
        assertEquals(4, before);
        left.putStack(new ItemStack(item, 1));
        right.putStack(new ItemStack(item, 1));
        assertEquals(CraftStationAction.BatchSafetyPolicy.UNCONFIRMED,
                CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(
                        0, 1, before == CraftResultPickup.gridItems(grid)));
    }

    @Test
    void slotLimitsAndReadOnlySlotsAreRespectedBeforeClickingTheResult() {
        Slot blocked = new Slot(inventory, 1, 0, 0) {
            @Override public boolean isItemValid(ItemStack stack) { return false; }
        };
        Slot small = new Slot(inventory, 3, 0, 0) {
            @Override public int getSlotStackLimit() { return 1; }
        };
        var output = new ItemStack(item, 2);
        assertTrue(CraftResultPickup.destinations(List.of(small, blocked), output).isEmpty());
        assertEquals(List.of(small, empty), CraftResultPickup.destinations(List.of(small, blocked, empty), output));
    }
}
