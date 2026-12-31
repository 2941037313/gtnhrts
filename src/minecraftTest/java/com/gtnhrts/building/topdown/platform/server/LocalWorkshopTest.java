package com.gtnhrts.building.topdown.platform.server;

import com.gtnhrts.world.BlockPos3;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.LongHashMap;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.Test;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalWorkshopTest {
    @Test void readsLoadedChestWithoutOpeningItAndRejectsMissingChunkOrChangedPair() {
        var world = mock(WorldServer.class);
        var provider = mock(ChunkProviderServer.class);
        world.theChunkProviderServer = provider;
        provider.loadedChunkHashMap = new LongHashMap();
        var player = mock(EntityPlayerMP.class);
        var pos = new BlockPos3(-8, 64, 8);
        player.posX = pos.x;
        player.posY = pos.y;
        player.posZ = pos.z;
        var target = new LocalWorkshop.Target(pos, LocalWorkshop.Kind.CHEST, -1, null);
        assertNull(LocalWorkshop.readTarget(world, player, target));
        verify(world, never()).getChunkFromChunkCoords(anyInt(), anyInt());
        verify(world, never()).getTileEntity(anyInt(), anyInt(), anyInt());
        var chunk = mock(Chunk.class);
        chunk.isChunkLoaded = true;
        chunk.chunkTileEntityMap = new HashMap<>();
        var chest = new TileEntityChest();
        chest.xCoord = -8;
        chest.yCoord = 64;
        chest.zCoord = 8;
        chest.setWorldObj(world);
        var stack = new ItemStack(new ItemFluidContainer(0, 1000), 13, 0);
        chest.setInventorySlotContents(2, stack);
        chunk.chunkTileEntityMap.put(new ChunkPosition(8, 64, 8), chest);
        provider.loadedChunkHashMap.add(ChunkCoordIntPair.chunkXZ2Int(-1, 0), chunk);
        var block = mock(net.minecraft.block.BlockChest.class, CALLS_REAL_METHODS);
        when(world.getBlock(-8, 64, 8)).thenReturn(block);
        when(world.getTileEntity(-8, 64, 8)).thenReturn(chest);
        when(world.getEntitiesWithinAABB(any(), any())).thenReturn(java.util.List.of());
        var result = LocalWorkshop.readTarget(world, player, target);
        assertNotNull(result);
        assertEquals(27, result.slots());
        assertEquals(13, result.items().get(0).stackSize);
        stack.stackSize = 2;
        assertEquals(13, result.items().get(0).stackSize);
        assertEquals(0, chest.numPlayersUsing);
        assertNull(LocalWorkshop.readTarget(world, player,
                new LocalWorkshop.Target(pos, target.kind(), -1, pos.offset(1, 0, 0))));
        player.posX += 20;
        assertEquals(2, LocalWorkshop.readTarget(world, player, target).items().get(0).stackSize);
        assertEquals(0, chest.numPlayersUsing);
        var hopper = new net.minecraft.tileentity.TileEntityHopper();
        hopper.setWorldObj(world);
        hopper.setInventorySlotContents(4, stack);
        chunk.chunkTileEntityMap.put(new ChunkPosition(8, 64, 8), hopper);
        var outlet = LocalWorkshop.readTarget(world, player, target);
        assertEquals(5, outlet.slots());
        assertEquals(2, outlet.items().get(0).stackSize);
        var barrel = new ganymedes01.etfuturum.tileentities.TileEntityBarrel();
        barrel.setWorldObj(world);
        barrel.setInventorySlotContents(0, stack);
        chunk.chunkTileEntityMap.put(new ChunkPosition(8, 64, 8), barrel);
        assertEquals(2, LocalWorkshop.readTarget(world, player, target).items().get(0).stackSize);
        verify(provider, never()).provideChunk(anyInt(), anyInt());
    }
}
