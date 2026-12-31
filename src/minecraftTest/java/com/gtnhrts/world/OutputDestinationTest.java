package com.gtnhrts.world;

import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityHopper;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OutputDestinationTest {
    @Test void fiveSlotHopperCanPullOnItsOwnAndStopsBeingTheEndpointWhenConnected() {
        var world = mock(World.class);
        var source = new BlockPos3(5, 72, 4);
        var hopper = new BlockPos3(5, 71, 4);
        var tile = new TileEntityHopper();
        var registry = StationRegistry.get();
        when(world.blockExists(5, 71, 4)).thenReturn(true);
        when(world.getTileEntity(5, 71, 4)).thenReturn(tile);
        when(world.getBlockMetadata(5, 71, 4)).thenReturn(5);
        assertNull(GtMachineInspector.itemOutputBox(world, source, ForgeDirection.DOWN, false));
        when(world.blockExists(6, 71, 4)).thenReturn(true);
        assertEquals(hopper, GtMachineInspector.itemOutputBox(world, source, ForgeDirection.DOWN, false));
        assertEquals(hopper, GtMachineInspector.itemOutputBox(world, source, ForgeDirection.DOWN, true));
        assertNull(GtMachineInspector.itemOutputBox(world, hopper.offset(-1, 0, 0), ForgeDirection.EAST, false));
        assertFalse(registry.isAutomationBufferStorage(world, hopper));
        assertEquals(StationType.STORAGE, registry.inspectMachineIo(world, hopper).type);
        var player = new net.minecraft.entity.player.InventoryPlayer(null);
        var window = new net.minecraft.inventory.ContainerHopper(player, tile);
        var slots = com.gtnhrts.interaction.click.ContainerSlotAdapter.inspect(window, null, tile);
        assertEquals(5, slots.storageSlots.size());
        assertEquals(36, slots.playerSlots.size());
        when(world.getTileEntity(6, 71, 4)).thenReturn(new TileEntityChest());
        assertEquals(new BlockPos3(6, 71, 4), GtMachineInspector.itemOutputBox(world, source, ForgeDirection.DOWN, false));
        assertTrue(registry.isAutomationBufferStorage(world, hopper));
        assertNull(registry.inspectMachineIo(world, hopper));
    }

    @Test void followsOnlyTheLoadedHopperOutletAndStopsOnLoops() {
        var world = mock(World.class);
        var first = new BlockPos3(-3, 129, 10);
        when(world.blockExists(-3, 129, 10)).thenReturn(true);
        when(world.getTileEntity(-3, 129, 10)).thenReturn(new TileEntityHopper());
        when(world.getBlockMetadata(-3, 129, 10)).thenReturn(5);
        when(world.blockExists(-2, 129, 10)).thenReturn(true);
        when(world.getTileEntity(-2, 129, 10)).thenReturn(new TileEntityHopper());
        when(world.getBlockMetadata(-2, 129, 10)).thenReturn(3);
        assertNull(GtMachineInspector.outputDestination(world, first));
        verify(world, never()).getTileEntity(-2, 129, 11);
        when(world.blockExists(-2, 129, 11)).thenReturn(true);
        assertEquals(new BlockPos3(-2, 129, 10), GtMachineInspector.outputDestination(world, first));
        when(world.getTileEntity(-2, 129, 11)).thenReturn(new TileEntityChest());
        assertEquals(new BlockPos3(-2, 129, 11), GtMachineInspector.outputDestination(world, first));
        when(world.getBlockMetadata(-2, 129, 10)).thenReturn(4);
        assertNull(GtMachineInspector.outputDestination(world, first));
    }
}
