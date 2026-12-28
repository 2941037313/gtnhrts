package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.block.Block;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OilSpringScanTest {
    private static WorldClient overworld() throws ReflectiveOperationException {
        var world = mock(WorldClient.class);
        var provider = World.class.getField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProviderSurface());
        return world;
    }

    @Test void shallowSurfacePoolCanBeVisitedAfterReloadWithoutBecomingSeedEvidence() throws Exception {
        var world = overworld();
        var provider = mock(IChunkProvider.class);
        when(world.getChunkProvider()).thenReturn(provider);
        var oil = mock(Block.class);
        var chunk = new Chunk(world, -1, 0) {
            @Override public int getHeightValue(int x, int z) { return 65; }
            @Override public Block getBlock(int x, int y, int z) {
                return y == 64 && z == 3 && (x == 7 || x == 8) ? oil : null;
            }
            @Override public int getBlockMetadata(int x, int y, int z) { return 0; }
        };
        chunk.isChunkLoaded = true;
        var survey = new NaturalSurvey();
        try (var registry = mockStatic(GameRegistry.class)) {
            registry.when(() -> GameRegistry.findBlock("BuildCraft|Energy", "blockOil")).thenReturn(oil);
            survey.identify(world);
        }
        assertTrue(survey.observeOil(world, chunk));
        assertFalse(survey.observeOil(world, chunk));
        assertEquals(List.of(new com.gtnhrts.world.BlockPos3(-9, 64, 3)), survey.surfaceOil());
        assertTrue(survey.springs().isEmpty());
        var data = new SeedScanStore.Data();
        survey.copyTo(data);
        var restored = new NaturalSurvey();
        restored.restore(data);
        assertEquals(survey.surfaceOil(), restored.surfaceOil());
        assertTrue(restored.springs().isEmpty());
        verify(world, never()).getChunkFromChunkCoords(anyInt(), anyInt());
    }

    @Test void readsOnlyLoadedSourceBlocksAndRefreshesTheSolverSnapshotOnArrival() throws Exception {
        var world = overworld();
        var chunks = mock(IChunkProvider.class);
        when(world.getChunkProvider()).thenReturn(chunks);
        var oil = mock(Block.class);
        // 实测世界 A，喷口 (207,78,110) 正好位于区块东沿。
        var west = new Chunk(world, 12, 6) {
            int meta;
            @Override public int getHeightValue(int x, int z) { return x == 15 && z == 14 ? 79 : 64; }
            @Override public Block getBlock(int x, int y, int z) {
                return x == 15 && z == 14 && y >= 40 && y <= 78 ? oil : null;
            }
            @Override public int getBlockMetadata(int x, int y, int z) { return meta; }
        };
        var east = new Chunk(world, 13, 6) {
            @Override public int getHeightValue(int x, int z) { return 64; }
        };
        west.isChunkLoaded = east.isChunkLoaded = true;
        when(chunks.chunkExists(12, 6)).thenReturn(true);
        when(world.getChunkFromChunkCoords(12, 6)).thenReturn(west);
        var survey = new NaturalSurvey();
        try (var registry = mockStatic(GameRegistry.class)) {
            registry.when(() -> GameRegistry.findBlock("BuildCraft|Energy", "blockOil")).thenReturn(oil);
            survey.identify(world);
        }
        var before = survey.prepare();
        assertFalse(survey.observe(world, west, 12, 6));
        verify(world, never()).getChunkFromChunkCoords(anyInt(), anyInt());
        when(chunks.chunkExists(13, 6)).thenReturn(true);
        when(world.getChunkFromChunkCoords(13, 6)).thenReturn(east);
        west.meta = 1;
        assertFalse(survey.observe(world, east, 13, 6)); // 流动油
        west.meta = 0;
        assertTrue(survey.observe(world, east, 13, 6));
        assertFalse(survey.observe(world, west, 12, 6));
        assertEquals(List.of(new OilSpringObs(207, 78, 110, false)), survey.springs());
        assertEquals(List.of(new com.gtnhrts.world.BlockPos3(207, 78, 110)), survey.surfaceOil());
        assertEquals(0, before.oil().size());
        assertTrue(survey.prepare().oil().test(735901846325137189L));
        assertTrue(survey.removeSpring(survey.springs().get(0)));
        assertEquals(0, survey.prepare().oil().size());
    }

    @Test void fourthSpringEnablesTheWorkerAndThePublishedResultUsesItsOriginalSnapshot() throws Exception {
        var world = overworld();
        var ores = NaturalRecoveryTest.originOnly();
        var rocks = NaturalRecoveryTest.rocks();
        try (var loader = mockStatic(Loader.class); var scanners = mockConstruction(WorldFeatureScanner.class)) {
            var cracker = new GtnhSeedCracker();
            var scanner = cracker.getScanner();
            when(scanner.supportsSmallOres()).thenReturn(true);
            when(scanner.getTerrain()).thenReturn(new TerrainSurvey().snapshot());
            var samples = new AtomicReference<>(new NaturalSurvey.Prepared(ores, rocks, NaturalRecoveryTest.oil(3)));
            when(scanner.naturalSamples()).thenAnswer(call -> samples.get());
            assertFalse(cracker.startRecovery(world, null));
            samples.set(new NaturalSurvey.Prepared(ores, rocks, NaturalRecoveryTest.oil(4)));
            var result = new CompletableFuture<SeedResolution>();
            assertTrue(cracker.startRecovery(world, result::complete));
            samples.set(new NaturalSurvey.Prepared(ores, rocks, NaturalRecoveryTest.oil(5)));
            assertEquals(new SeedResolution(SeedResolution.Kind.WORLD, NaturalRecoveryTest.WORLD),
                    result.get(20, TimeUnit.SECONDS));
            assertEquals(GtnhSeedCracker.Status.CRACKED, cracker.getStatus());
            assertTrue(cracker.oilResult().endsWith("4/4"), cracker.oilResult());
            cracker.clearResult();
            assertTrue(cracker.oilResult().isEmpty());
        }
    }
}
