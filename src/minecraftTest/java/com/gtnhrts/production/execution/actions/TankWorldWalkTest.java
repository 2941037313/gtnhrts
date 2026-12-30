package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TankWorldWalkTest {
    @Test void tankWalkUsesOnlyVisibleStandsAndRechecksAfterLosingSight() {
        var tank = new BlockPos3(99, 65, -180);
        var west = tank.offset(-2, 0, 0);
        var east = tank.offset(2, 0, 0);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.thePlayer.posX = tank.x - 3.5;
        mc.thePlayer.posY = tank.y;
        mc.thePlayer.posZ = tank.z + 0.5;
        var tile = mock(TileEntity.class);
        when(mc.theWorld.getTileEntity(tank.x, tank.y, tank.z)).thenReturn(tile);
        var floor = mock(Block.class);
        when(floor.getMaterial()).thenReturn(Material.rock);
        when(mc.theWorld.blockExists(anyInt(), anyInt(), anyInt())).thenReturn(true);
        for (var stand : Set.of(west, east))
            when(mc.theWorld.getBlock(stand.x, stand.y - 1, stand.z)).thenReturn(floor);

        // Both sides have ground. A pipe intercepts every ray from one side.
        var visible = new java.util.HashSet<>(Set.of(east.x));
        when(mc.theWorld.rayTraceBlocks(any(Vec3.class), any(Vec3.class), eq(false))).thenAnswer(call -> {
            Vec3 eye = call.getArgument(0);
            int hitX = visible.contains((int) Math.floor(eye.xCoord)) ? tank.x : tank.x - 1;
            return new MovingObjectPosition(hitX, tank.y, tank.z, 4, Vec3.createVectorHelper(hitX, tank.y, tank.z));
        });
        var water = ItemKey.fluid("water");
        var access = mock(StorageAccessConfig.class);
        var engine = mock(NavigationEngine.class);
        var stations = mock(StationRegistry.class);
        try (var nav = mockStatic(NavigationEngine.class);
             var config = mockStatic(StorageAccessConfig.class);
             var registry = mockStatic(StationRegistry.class);
             var bridge = mockStatic(UnifiedStorageBridge.class);
             var windows = mockStatic(HeadlessContainerHelper.class);
             var tables = mockStatic(RequestTableFetch.class)) {
            nav.when(NavigationEngine::get).thenReturn(engine);
            config.when(StorageAccessConfig::get).thenReturn(access);
            registry.when(StationRegistry::get).thenReturn(stations);
            when(access.isStorageReadable(tank, null, water)).thenReturn(true);
            when(stations.findHolderSide(eq(tank), any(), any())).thenReturn(-1);
            bridge.when(() -> UnifiedStorageBridge.isStandaloneFluidTank(tile)).thenReturn(true);
            var fetch = new StorageFetchAction(tank, Map.of(water, 1000));
            assertEquals(RUNNING, fetch.tick(mc));
            verify(engine).approach(eq(new Goals.VisibleStand(tank, Set.of(east), false)), anyBoolean(), anyBoolean());

            mc.thePlayer.posX = east.x + 0.5;
            assertEquals(RUNNING, fetch.tick(mc));
            verify(engine).cancel();
            visible.clear();
            visible.add(west.x);
            assertEquals(RUNNING, fetch.tick(mc));
            verify(engine).approach(eq(new Goals.VisibleStand(tank, Set.of(west), false)), anyBoolean(), anyBoolean());

            visible.clear();
            assertTrue(InputOverrideHandler.fullReachVantages(mc, tank, null).isEmpty());
            var sealed = new StorageFetchAction(tank, Map.of(water, 1000));
            assertEquals(FAILED, sealed.tick(mc));
            assertTrue(sealed.getFailureReason().contains("line-of-sight blocked"));
            verify(engine, times(2)).approach(any(), anyBoolean(), anyBoolean());
        }
    }
}
