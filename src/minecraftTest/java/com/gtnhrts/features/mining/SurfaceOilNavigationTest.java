package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.seedcracker.GtnhSeedCracker;
import com.gtnhrts.features.mining.seedcracker.WorldFeatureScanner;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SurfaceOilNavigationTest {
    @Test void scanStaysStillAndExploreChangesFromSpiralToNewPoolWhileKeepingManualVisitsSeparate() throws Exception {
        var manager = mock(MiningManager.class);
        var cracker = mock(GtnhSeedCracker.class);
        var scanner = mock(WorldFeatureScanner.class);
        var engine = mock(NavigationEngine.class);
        var tasks = mock(TaskManager.class);
        var mc = mock(Minecraft.class);
        mc.theWorld = mock(WorldClient.class);
        var provider = World.class.getField("provider");
        provider.setAccessible(true);
        provider.set(mc.theWorld, new WorldProviderSurface());
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.gameSettings = mock(GameSettings.class);
        mc.gameSettings.renderDistanceChunks = 3;
        mc.thePlayer.posY = 64;
        when(mc.thePlayer.getHealth()).thenReturn(20f);
        when(manager.getSeedCracker()).thenReturn(cracker);
        when(cracker.getScanner()).thenReturn(scanner);
        var oil = mock(Block.class);
        when(scanner.oilBlock()).thenReturn(oil);
        when(scanner.scanSurfaceOil(eq(mc.theWorld),anyInt(),anyInt())).thenReturn(true);
        var old = new BlockPos3(66, 64, 0);
        var fresh = new BlockPos3(-55, 64, 8);
        when(scanner.surfaceOil()).thenReturn(List.of(old));
        var search = new SurfaceOilNavigation(manager);
        try (var client = mockStatic(Minecraft.class);
             var navigation = mockStatic(NavigationEngine.class);
             var actions = mockStatic(TaskManager.class);
             var notices = mockStatic(MuoniumIslandBridge.class)) {
            client.when(Minecraft::getMinecraft).thenReturn(mc);
            navigation.when(NavigationEngine::get).thenReturn(engine);
            actions.when(TaskManager::get).thenReturn(tasks);
            search.scan();
            for (int i = 0; i < 3; i++) search.tick(mc);
            assertFalse(search.active());
            verify(scanner, times(25)).scanSurfaceOil(eq(mc.theWorld), anyInt(), anyInt());
            verify(engine,never()).setGoalAndPath(any(),anyBoolean(),anyBoolean(),anyBoolean(),anyBoolean());

            search.explore();
            for (int i = 0; i < 3; i++) search.tick(mc);
            var goals = ArgumentCaptor.forClass(Goal.class);
            verify(engine).setGoalAndPath(goals.capture(),eq(false),eq(false),eq(true),eq(false));
            var first = goals.getValue();
            assertTrue(first.isInGoal(32, 64, 0));
            when(engine.ownsGoal(first)).thenReturn(true);
            when(scanner.surfaceOil()).thenReturn(List.of(old, fresh));
            when(scanner.surveyRevision()).thenReturn(1L);
            search.tick(mc);
            verify(engine,times(2)).setGoalAndPath(goals.capture(),eq(false),eq(false),eq(true),eq(false));
            assertTrue(goals.getValue().isInGoal(fresh));
            assertFalse(goals.getValue().isInGoal(old));
            when(engine.ownsGoal(goals.getValue())).thenReturn(true);
            search.stop();
            assertFalse(search.active());
            verify(engine, times(2)).cancel();

            search.visit(old);
            search.tick(mc);
            verify(engine,times(3)).setGoalAndPath(goals.capture(),eq(false),eq(false),eq(true),eq(false));
            assertTrue(goals.getValue().isInGoal(old));
            when(engine.isBusy()).thenReturn(true);
            search.tick(mc);
            assertFalse(search.active());
            verify(engine, times(2)).cancel();
        }
    }
}
