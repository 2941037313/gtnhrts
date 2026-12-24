package com.gtnhrts.compat;

import com.gtnhrts.compat.Ae2Repository.Rows;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Ae2RepositoryTest {
    private record Row(ItemStack prototype, long amount) {}

    private static Ae2Snapshot decode(Set<?> rows, long revision) {
        return Rows.decode(rows, revision, Row.class, Row::amount, row -> Rows.single(row.prototype(), false));
    }

    @Test void keepsLongQuantitiesSeparateFromTheMutablePrototype() {
        ItemStack original = new ItemStack(new Item(), 17, 2);
        original.setTagCompound(new NBTTagCompound());
        original.getTagCompound().setInteger("amount", 355);
        var sample = decode(Set.of(new Row(original, Long.MAX_VALUE), new Row(null, 0)), 19);
        assertEquals(Ae2Status.AVAILABLE, sample.status());
        assertEquals(19, sample.inventoryRevision());
        assertEquals(1, sample.entries().size());
        var item = sample.entries().get(0);
        assertEquals(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, item.count);
        assertEquals(1, item.template.stackSize);
        assertEquals(17, original.stackSize);
        item.template.getTagCompound().setInteger("amount", 0);
        assertEquals(355, original.getTagCompound().getInteger("amount"));
    }

    @Test void missingChannelsOrBadPositiveRowsCannotPublishEmptyOrPartialData() {
        assertEquals(Ae2Status.UNAVAILABLE, decode(null, 1).status());
        assertEquals(Ae2Status.EMPTY, decode(Set.of(), 2).status());
        assertEquals(Ae2Status.EMPTY, decode(Set.of(new Row(null, 0)), 3).status());
        var valid = new Row(new ItemStack(new Item()), 22);
        var partial = decode(Set.of(valid, new Row(null, 1)), 4);
        assertFalse(partial.available());
        assertTrue(partial.entries().isEmpty());
        assertFalse(decode(Set.of(valid, "wrong channel"), 5).available());
    }
}
