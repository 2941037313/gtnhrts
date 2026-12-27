package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SmelteryIngotSlotTest {
    private final Item item = new Item() {{ setHasSubtypes(true); }};
    private final ItemStack[] contents = new ItemStack[37];
    private final ItemKey key = ItemKeyAdapter.fromStack(new ItemStack(item, 1, 5));

    @Test
    void onlyANewExactStackInAUsablePlayerSlotCanBeRecordedOnce() {
        contents[1] = new ItemStack(item, 1, 5);
        contents[2] = new ItemStack(item, 1, 6);
        var empty = SmelteryIngotReceipts.emptySlots(contents);
        contents[36] = new ItemStack(item, 1, 5);
        contents[8] = new ItemStack(item, 1, 6);
        assertTrue(SmelteryIngotReceipts.arrival(contents, empty, key, 1) < 0);
        contents[13] = new ItemStack(item, 1, 5);
        assertEquals(13, SmelteryIngotReceipts.arrival(contents, empty, key, 1));
        assertTrue(SmelteryIngotReceipts.arrival(contents, empty, key, 1) < 0);
    }

    @Test
    void mergedAmbiguousTaggedAndWrongQuantityPickupsAreNeverAttributedToThisOrder() {
        contents[0] = new ItemStack(item, 1, 5);
        var empty = SmelteryIngotReceipts.emptySlots(contents);
        contents[0].stackSize++;
        assertTrue(SmelteryIngotReceipts.arrival(contents, empty, key, 1) < 0);
        contents[1] = new ItemStack(item, 1, 5);
        contents[2] = new ItemStack(item, 1, 5);
        assertTrue(SmelteryIngotReceipts.arrival(contents, empty, key, 1) < 0);
        contents[3] = new ItemStack(item, 1, 5);
        contents[3].setTagCompound(new NBTTagCompound());
        assertTrue(SmelteryIngotReceipts.arrival(contents, empty, key, 1) < 0);
        contents[4] = new ItemStack(item, 2, 5);
        assertTrue(SmelteryIngotReceipts.arrival(contents, empty, key, 1) < 0);
    }
}
