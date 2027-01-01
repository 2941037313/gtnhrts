package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityFurnace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FurnaceContainerSyncTest {
    @Test
    void actualWindowInventoryAndProgressOverrideStaleWorldTile() {
        TileEntityFurnace stale = new TileEntityFurnace();
        stale.furnaceBurnTime = 500;
        TileEntityFurnace opened = new TileEntityFurnace();
        opened.setInventorySlotContents(0, new ItemStack(new Item(), 2));
        ContainerFurnace window = new ContainerFurnace(new InventoryPlayer(null), opened);
        TileEntityFurnace refreshed = new TileEntityFurnace();
        assertTrue(FurnaceWindow.reopenedAtSameFurnace(stale, refreshed, window));
        refreshed.xCoord++;
        assertFalse(FurnaceWindow.reopenedAtSameFurnace(stale, refreshed, window));
        assertFalse(FurnaceWindow.reopenedAtSameFurnace(stale, opened, null));
        WorldStation station = WorldStation.vanillaFurnace(new BlockPos3(5, 64, 5));
        ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(window, station, stale);
        FurnaceWindow unlit = FurnaceWindow.read(slots, stale, false);
        assertEquals(2, unlit.inputs());
        assertTrue(unlit.needsFuel());
        assertEquals(400, unlit.fuelDeficit(2, 200, 0));

        window.updateProgressBar(0, 100);
        window.updateProgressBar(1, 300);
        FurnaceWindow lit = FurnaceWindow.read(slots, stale, false);
        assertTrue(lit.cooking());
        assertEquals(0, lit.fuelDeficit(2, 200, 0));
        opened.setInventorySlotContents(0, null);
        assertFalse(FurnaceWindow.read(slots, stale, true).cooking());
    }
}
