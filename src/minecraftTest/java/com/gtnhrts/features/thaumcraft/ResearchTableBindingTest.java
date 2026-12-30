package com.gtnhrts.features.thaumcraft;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ResearchTableBindingTest {
    abstract static class Table extends TileEntity implements IInventory {}

    @Test void genericReplacementScreenUsesTheTableBehindItsSlots() {
        var window = new Container() {
            @Override public boolean canInteractWith(EntityPlayer player) { return true; }
        };
        window.inventorySlots.add(new Slot(mock(IInventory.class), 0, 0, 0));
        assertNull(Tc4ResearchAutoController.boundTable(window, Table.class));
        var table = mock(Table.class);
        window.inventorySlots.add(new Slot(table, 1, 0, 0));
        assertSame(table, Tc4ResearchAutoController.boundTable(window, Table.class));
        assertNull(Tc4ResearchAutoController.boundTable(null, Table.class));
    }
}
