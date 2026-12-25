package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.MachineTransfer.Kind;
import com.gtnhrts.production.execution.actions.MachineTransfer.Solid;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityFurnace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MachineTransferContainerTest {
    @Test
    void assemblerSkipsRejectedFullAndIncompatibleSlotsBeforePickingUpTheInput() {
        var parts = new InventoryBasic("assembler", false, 4);
        var slots = ContainerSlotAdapter.inspect(null, null, null);
        slots.machineInputSlots.add(new Slot(parts, 0, 0, 0) {
            @Override public boolean isItemValid(ItemStack stack) { return false; }
        });
        slots.machineInputSlots.add(new Slot(parts, 1, 0, 0) {
            @Override public int getSlotStackLimit() { return 1; }
        });
        var source = new ItemStack(new Item(), 2);
        var key = ItemKeyAdapter.fromStack(source);
        parts.setInventorySlotContents(1, new ItemStack(source.getItem()));
        var other = source.copy();
        other.setTagCompound(new NBTTagCompound());
        other.getTagCompound().setString("material", "other");
        assertTrue(ItemKeyAdapter.stackMatches(other, key));
        parts.setInventorySlotContents(2, other);
        slots.machineInputSlots.add(new Slot(parts, 2, 0, 0));
        assertNull(MachineProcessAction.findFreeMachineInputSlot(slots, key, source, 0, false, 2, true));
        var free = new Slot(parts, 3, 0, 0);
        slots.machineInputSlots.add(free);
        assertSame(free, MachineProcessAction.findFreeMachineInputSlot(slots, key, source, 0, false, 2, true));
        parts.setInventorySlotContents(2, source.copy());
        assertSame(slots.machineInputSlots.get(2),
                MachineProcessAction.findFreeMachineInputSlot(slots, key, source, 0, false, 2, true));
    }

    @Test
    void reopenedFurnaceNeedsTheSameSlotAndBothSidesOfTheMove() {
        var player = new InventoryPlayer(null);
        var item = new Item();
        player.setInventorySlotContents(11, new ItemStack(item, 64));
        var first = new ContainerFurnace(player, new TileEntityFurnace());
        var deposit = new Solid(player, Kind.INPUT, first.getSlot(0), player.mainInventory[11], null, 32, 0);
        var tile = new TileEntityFurnace();
        var reopened = new ContainerFurnace(player, tile);
        var slots = ContainerSlotAdapter.inspect(reopened, WorldStation.vanillaFurnace(new BlockPos3(1, 2, 3)), tile);
        assertTrue(deposit.matches(slots, reopened.getSlot(0)));
        assertFalse(deposit.matches(slots, reopened.getSlot(1)));

        player.setItemStack(player.decrStackSize(11, 32));
        assertEquals(0, deposit.received(player, reopened.getSlot(0)));
        player.setItemStack(null);
        tile.setInventorySlotContents(1, new ItemStack(item, 32));
        assertEquals(0, deposit.received(player, reopened.getSlot(0)));
        tile.setInventorySlotContents(0, new ItemStack(item, 32));
        assertEquals(32, deposit.received(player, reopened.getSlot(0)));
    }

    @Test
    void matchingMetadataWithoutTheOriginalTagsIsNotTheFurnaceOutput() {
        var player = new InventoryPlayer(null);
        var tile = new TileEntityFurnace();
        var window = new ContainerFurnace(player, tile);
        var item = new Item();
        var stack = new ItemStack(item, 12);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("material", "chosen");
        tile.setInventorySlotContents(2, stack);
        var output = window.getSlot(2);
        var take = new Solid(player, Kind.OUTPUT, output, stack, null, stack.stackSize, 0);

        var wrong = stack.copy();
        wrong.getTagCompound().setString("material", "other");
        tile.setInventorySlotContents(2, null);
        player.setInventorySlotContents(12, wrong);
        assertEquals(0, take.received(player, output));
        player.setInventorySlotContents(12, stack);
        assertEquals(12, take.received(player, output));
        player.setInventorySlotContents(13, stack.copy());
        assertEquals(0, take.received(player, output));
    }
}
