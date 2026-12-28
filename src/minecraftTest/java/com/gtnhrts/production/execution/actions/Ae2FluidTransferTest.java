package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.Ae2FluidTransfer.confirmed;
import static com.gtnhrts.interaction.click.ClickPrediction.same;
import static org.junit.jupiter.api.Assertions.*;

class Ae2FluidTransferTest {
    private final ItemKey rubber = ItemKey.fluid("molten.rubber");

    private Ae2Snapshot stock(long amount, long revision) {
        return new Ae2Snapshot(amount == 0 ? Ae2Status.EMPTY : Ae2Status.AVAILABLE, List.of(), revision,
                amount == 0 ? Map.of() : Map.of(rubber, amount), true);
    }

    @Test void singleLargeCarrierReturnsToItsHotbarSlotForFillAndDeposit() {
        var item = new DirectFluidInputTest.PortableTank();
        var source = new ItemStack(item, 1, 32405);
        item.fill(source, DirectFluidInputTest.fluid(3000), true);
        var more = source.copy();
        item.fill(more, DirectFluidInputTest.fluid(144), true);
        var inventory = new net.minecraft.entity.player.InventoryPlayer(null);
        var slot = new net.minecraft.inventory.Slot(inventory, 3, 0, 0);
        slot.putStack(source);
        var exchange = new com.gtnhrts.compat.UnifiedStorageBridge.FluidExchange(
                ItemKey.fluid("water"), 144, source, more, false);
        try (var manager = org.mockito.Mockito.mockStatic(com.gtnhrts.production.execution.TaskManager.class);
             var adapter = org.mockito.Mockito.mockStatic(com.gtnhrts.production.recipe.ItemKeyAdapter.class,
                     org.mockito.Mockito.CALLS_REAL_METHODS)) {
            manager.when(() -> com.gtnhrts.production.execution.TaskManager.isReservedProductionHotbarSlot(3)).thenReturn(true);
            adapter.when(() -> com.gtnhrts.production.recipe.ItemKeyAdapter.getCachedRegistryId(item))
                    .thenReturn("gregtech:gt.metaitem.01");
            assertTrue(Ae2FluidTransfer.canExchange(3, source));
            assertSame(slot, Ae2FluidTransfer.landing(List.of(slot), slot, exchange));
            slot.putStack(more);
            assertSame(slot, Ae2FluidTransfer.landing(List.of(slot), slot,
                    new com.gtnhrts.compat.UnifiedStorageBridge.FluidExchange(exchange.fluid(), 3144,
                            more, new ItemStack(item, 1, 32405), true)));
            more.stackSize = 2;
            assertFalse(Ae2FluidTransfer.canExchange(3, more));
            assertNull(Ae2FluidTransfer.landing(List.of(slot), slot, exchange));
        }
    }

    @Test void bothContainerCountsAndBothLiquidBalancesMustAgreeWithAnActualNewPacket() {
        var before = stock(144, 5);
        var empty = stock(0, 6);
        assertTrue(confirmed(before, empty, rubber, 144, 144, -1, 1));
        assertTrue(confirmed(empty, stock(144, 7), rubber, -144, -144, -1, 1));
        assertFalse(confirmed(before, stock(0, 5), rubber, 144, 144, -1, 1));
        assertFalse(confirmed(before, new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 6), rubber, 144, 144, -1, 1));
        assertFalse(confirmed(before, stock(144, 6), rubber, 144, 144, -1, 1));
        assertFalse(confirmed(before, empty, rubber, 144, 143, -1, 1));
        assertFalse(confirmed(before, empty, rubber, 144, 144, -2, 1));
        assertFalse(confirmed(before, empty, rubber, 144, 144, -1, 0));
        assertFalse(confirmed(empty, stock(93, 7), rubber, -144, -93, -1, 1));
        assertTrue(confirmed(stock(Long.MAX_VALUE, 1), stock(Long.MAX_VALUE - 1, 2), rubber, 1, 1, -1, 1));
    }

    @Test void readOnlyRecheckIsOnlyNeededForARejectionWithoutANewInventoryPacket() {
        var same = stock(144, 6);
        assertTrue(Ae2FluidTransfer.needsRecheck(same, stock(144, 6)));
        assertFalse(Ae2FluidTransfer.needsRecheck(new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 6), same));
        assertFalse(Ae2FluidTransfer.needsRecheck(same, stock(144, 7)));
        assertFalse(Ae2FluidTransfer.needsRecheck(same, stock(144, 5)));
        assertFalse(Ae2FluidTransfer.needsRecheck(stock(144, 0), stock(144, 0)));
        assertFalse(Ae2FluidTransfer.needsRecheck(same, new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 6)));
    }

    @Test void emptyIc2TagMayDisappearButAnyRealDataOrCountChangeStopsTheMove() {
        var cell = new ItemStack(new Item(), 1, 4);
        var other = cell.copy();
        other.setTagCompound(new NBTTagCompound());
        assertTrue(same(cell, other));
        other.stackSize++;
        assertFalse(same(cell, other));
        other.stackSize--;
        other.getTagCompound().setInteger("amount", 1);
        assertFalse(same(cell, other));
        assertFalse(same(cell, null));
    }
}
