package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrderStorageReturnsTest {
    @Test
    void swappingAnOwnedToolWithTheBorrowedOneWhilePausedStopsTheReturn() {
        var original = new OrderStorageReturns.Counts();
        var inPlace = new OrderStorageReturns.Counts();
        var swapped = new OrderStorageReturns.Counts();
        var tag = new NBTTagCompound();
        var stack = new ItemStack(new Item());
        stack.setTagCompound(tag);
        var stats = new NBTTagCompound();
        tag.setTag("GT.ToolStats", stats);
        stats.setLong("Damage", 55L);
        original.observe(10, stack);
        inPlace.observe(10, stack);
        swapped.observe(11, stack);
        stats.setLong("Damage", 5L);
        inPlace.observe(11, stack);
        swapped.observe(10, stack);
        assertTrue(original.originalToolsIntact(inPlace, 1));
        assertFalse(original.originalToolsIntact(swapped, 1));
        assertFalse(original.originalToolsIntact(new OrderStorageReturns.Counts(), 1));
    }

    @Test
    void aLaterPickupWithTheSameMaterialButDifferentWearCannotBeMistakenForTheLoan() {
        var before = new OrderStorageReturns.Counts();
        var bag = new OrderStorageReturns.Counts();
        var tag = new NBTTagCompound();
        var stack = new ItemStack(new Item());
        stack.setTagCompound(tag);
        var stats = new NBTTagCompound();
        tag.setTag("GT.ToolStats", stats);
        stats.setString("PrimaryMaterial", "Steel");
        stats.setLong("Damage", 105L);
        bag.observe(15, stack);
        assertTrue(before.originalToolsIntact(bag, 1));
        // The later pickup is in an earlier slot. A first-match policy would send it to the wrong box.
        stats.setLong("Damage", 250L);
        bag.observe(10, stack);
        assertFalse(before.originalToolsIntact(bag, 1));
    }

    @Test
    void rawDurabilityProtectsThePersonalToolEvenWhenItemKeysIgnoreWear() {
        var tool = new Item() {{ setMaxStackSize(1); setMaxDamage(238); }};
        var key = ItemKey.of("minecraft:shears", ItemKey.WILDCARD_META);
        assertTrue(StorageReturnPolicy.applies("minecraft:shears", key, false));
        assertTrue(StorageReturnPolicy.applies("tools", key, true));
        var personal = new ItemStack(tool, 1, 120);
        var borrowed = new ItemStack(tool, 1, 7);
        assertNull(personal.getTagCompound());
        var before = new OrderStorageReturns.Counts();
        before.observe(12, personal);

        borrowed.setItemDamage(8);
        var normal = new OrderStorageReturns.Counts();
        normal.observe(12, personal);
        normal.observe(18, borrowed);
        assertTrue(before.originalToolsIntact(normal, 1), "The borrowed tool can wear during use");

        var swapped = new OrderStorageReturns.Counts();
        swapped.observe(12, borrowed);
        swapped.observe(18, personal);
        assertFalse(before.originalToolsIntact(swapped, 1), "Never return the personal tool from its new slot");

        personal.setItemDamage(121);
        var changed = new OrderStorageReturns.Counts();
        changed.observe(12, personal);
        changed.observe(18, borrowed);
        assertFalse(before.originalToolsIntact(changed, 1), "The original stack may be mutated in place");
        assertFalse(new OrderStorageReturns.Counts().originalToolsIntact(normal, 1),
                "A second untagged tool picked up after withdrawal makes the loan ambiguous");
    }

    @Test
    void gregTechWearIsIgnoredWithoutMutatingThePlayersStackOrErasingItsIdentity() {
        var mortar = GtCraftTools.Role.MORTAR.key();
        var tag = new NBTTagCompound();
        var stats = new NBTTagCompound();
        tag.setTag("GT.ToolStats", stats);
        stats.setString("PrimaryMaterial", "Steel");
        stats.setLong("Damage", 15L);
        var loan = OrderStorageReturns.identityTags(mortar, tag);
        assertNotSame(tag, loan);
        assertEquals(15L, stats.getLong("Damage"));
        stats.setLong("Damage", 16L);
        assertEquals(loan, OrderStorageReturns.identityTags(mortar, tag));
        stats.setString("PrimaryMaterial", "Titanium");
        assertNotEquals(loan, OrderStorageReturns.identityTags(mortar, tag));
        stats.setString("PrimaryMaterial", "Steel");
        tag.setString("CustomName", "My personal mortar");
        assertNotEquals(loan, OrderStorageReturns.identityTags(mortar, tag));
    }

    @Test
    void wearInOtherModTagsRemainsSignificant() {
        var tag = new NBTTagCompound();
        var tool = new NBTTagCompound();
        tool.setInteger("Damage", 7);
        tag.setTag("InfiTool", tool);
        var chisel = ItemKey.of("TConstruct:chisel#tic=1,2");
        var other = ItemKey.of("other:chisel");
        var loan = OrderStorageReturns.identityTags(chisel, tag);
        var regular = OrderStorageReturns.identityTags(other, tag);
        tool.setInteger("Damage", 8);
        assertEquals(loan, OrderStorageReturns.identityTags(chisel, tag));
        assertNotEquals(regular, OrderStorageReturns.identityTags(other, tag));
        assertNull(OrderStorageReturns.identityTags(other, null));
    }
}
