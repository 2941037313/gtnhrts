package com.gtnhrts.compat;

import appeng.container.slot.SlotCraftingMatrix;
import com.gtnhrts.compat.Ae2Repository.Rows;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Ae2RepositoryTest {
    @Test void moveRegionUsesTheContainerSlotAndChecksEveryMatrixItem() {
        var grid = new InventoryBasic("crafting", false, 9);
        var auxiliary = new InventoryBasic("upgrade", false, 1);
        auxiliary.setInventorySlotContents(0, new ItemStack(new Item()));
        var open = new Container() {
            {
                addSlotToContainer(new Slot(auxiliary, 0, 0, 0));
                for (int i = 8; i >= 0; i--) addSlotToContainer(new SlotCraftingMatrix(this, grid, i, 0, 0));
            }
            @Override public boolean canInteractWith(EntityPlayer player) { return true; }
        };
        assertEquals(-1, UnifiedStorageBridge.craftingRegionSlot(open, stack -> true));
        var first = new ItemStack(new Item());
        grid.setInventorySlotContents(6, first);
        assertEquals(3, UnifiedStorageBridge.craftingRegionSlot(open, stack -> stack == first));
        grid.setInventorySlotContents(0, new ItemStack(new Item()));
        assertEquals(-1, UnifiedStorageBridge.craftingRegionSlot(open, stack -> stack == first));
        open.getSlot(3).slotNumber = 6;
        assertEquals(-1, UnifiedStorageBridge.craftingRegionSlot(open, stack -> true));
    }

    private record Row(ItemStack prototype, long amount) {}
    private record FluidRow(FluidStack sample, long amount) {}

    private static FluidStack water(int amount) {
        var sample = mock(FluidStack.class);
        when(sample.getFluid()).thenReturn(new Fluid("water"));
        sample.amount = amount;
        return sample;
    }

    private static Ae2Snapshot liquids(Set<?> rows) {
        return Rows.withFluids(decode(Set.of(), 7), rows, FluidRow.class, FluidRow::amount, FluidRow::sample);
    }

    @Test void nativeOnlyIsUsableAndNeverFabricatesFilledItems() {
        var snapshot = liquids(Set.of(new FluidRow(water(Integer.MAX_VALUE), Long.MAX_VALUE), new FluidRow(null, 0)));
        assertTrue(snapshot.available());
        assertEquals(Ae2Status.AVAILABLE, snapshot.status());
        assertTrue(snapshot.fluidChannel());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(Long.MAX_VALUE, snapshot.fluids().get(ItemKey.fluid("water")));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.fluids().clear());
        assertEquals(Ae2Status.EMPTY, liquids(Set.of(new FluidRow(null, -1))).status());
        assertFalse(decode(Set.of(), 8).fluidChannel());
    }

    @Test void tagsAndCraftableRowsAreNeverOrdinaryFluidStock() {
        var tagged = water(2000);
        tagged.tag = new NBTTagCompound();
        tagged.tag.setInteger("temperature", 5);
        var plain = new FluidRow(water(144), 144);
        var snapshot = liquids(Set.of(plain, new FluidRow(tagged, 2000), new FluidRow(water(500), 0)));
        assertEquals(144L, snapshot.fluids().get(ItemKey.fluid("water")));
        assertFalse(liquids(Set.of(plain, "wrong channel")).available());
        assertFalse(liquids(Set.of(plain, new FluidRow(null, 3))).available());
        assertFalse(liquids(Set.of(plain, new FluidRow(water(10), 10))).available());
    }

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
