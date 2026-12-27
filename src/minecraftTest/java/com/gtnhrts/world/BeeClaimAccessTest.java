package com.gtnhrts.world;

import com.gtnhrts.features.bees.BeeBreedingAutoController;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.inventory.Container;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BeeClaimAccessTest {
    private final BlockPos3 home = new BlockPos3(15, 64, 7);
    private final BlockPos3 neighbor = home.offset(1, 0, 0);
    @TempDir File directory;

    private static final class TileApiary extends TileEntity {}

    @Test void emptyClaimsNeverProbeNearbyChunksAndOnlyTeamApiariesAreListed() {
        var access = StorageAccessConfig.createIsolatedForTest(new File(directory, "rules.properties"));
        var world = mock(WorldClient.class);
        var provider = mock(IChunkProvider.class);
        when(world.getChunkProvider()).thenReturn(provider);
        for (var pos : List.of(home, neighbor)) {
            var hive = new TileApiary();
            hive.xCoord = pos.x;
            hive.yCoord = pos.y;
            hive.zCoord = pos.z;
            var chunk = new Chunk(world, pos.x >> 4, 0);
            chunk.isChunkLoaded = true;
            chunk.chunkTileEntityMap.put(new ChunkPosition(pos.x & 15, pos.y, pos.z), hive);
            when(provider.chunkExists(pos.x >> 4, 0)).thenReturn(true);
            when(world.getChunkFromChunkCoords(pos.x >> 4, 0)).thenReturn(chunk);
        }
        var blacklist = mock(PassiveBlacklistStore.class);
        try (var config = mockStatic(StorageAccessConfig.class, CALLS_REAL_METHODS);
             var exclusion = mockStatic(PassiveBlacklistStore.class)) {
            config.when(StorageAccessConfig::get).thenReturn(access);
            exclusion.when(PassiveBlacklistStore::get).thenReturn(blacklist);
            access.initializeWorkRange(true);
            assertTrue(BeeBreedingAutoController.findNearbyApiaries(world, home, 1).isEmpty());
            verifyNoInteractions(provider);
            access.updateClaims(access.workChunks(), Set.of(WorkChunks.Cell.at(home)));
            assertEquals(List.of(home), BeeBreedingAutoController.findNearbyApiaries(world, home, 1));
            verify(provider, never()).chunkExists(1, 0);
            access.initializeWorkRange(false);
            assertEquals(List.of(home, neighbor), BeeBreedingAutoController.findNearbyApiaries(world, home, 1));
            when(blacklist.isBlacklisted(home)).thenReturn(true);
            assertEquals(List.of(neighbor), BeeBreedingAutoController.findNearbyApiaries(world, home, 1));
        }
    }

    @Test void withdrawnClaimCancelsTheVisitAndDiscardsQueuedClicksButAllowsClosing() throws Exception {
        var access = StorageAccessConfig.createIsolatedForTest(new File(directory, "rules.properties"));
        access.initializeWorkRange(true);
        access.updateClaims(access.workChunks(), Set.of(WorkChunks.Cell.at(neighbor)));
        var mc = mock(Minecraft.class);
        mc.thePlayer = mock(EntityClientPlayerMP.class);
        mc.theWorld = mock(WorldClient.class);
        try (var config = mockStatic(StorageAccessConfig.class, CALLS_REAL_METHODS); var games = mockStatic(Minecraft.class);
             var windows = mockStatic(HeadlessContainerHelper.class)) {
            games.when(Minecraft::getMinecraft).thenReturn(mc);
            config.when(StorageAccessConfig::get).thenReturn(access);
            for (String phase : List.of("WALK_AND_OPEN", "OPERATE_APIARY", "CLOSING")) {
                var walk = mock(WalkAndOpenAction.class);
                var controller = visiting(phase, walk);
                var clicks = (GuiClickDriver) field("clicker").get(controller);
                if (phase.equals("OPERATE_APIARY")) clicks.enqueueLeftClick(mock(Container.class), 0);
                controller.tick(mc);
                verify(walk, never()).tick(mc);
                assertTrue(clicks.isIdle());
                if (phase.equals("CLOSING")) {
                    verify(walk, never()).cancel(mc);
                    assertTrue(controller.isActive());
                } else {
                    verify(walk).cancel(mc);
                    assertFalse(controller.isActive());
                }
            }
            windows.verify(() -> HeadlessContainerHelper.closeServerContainerSafely(mc), times(2));
        }
    }

    private static java.lang.reflect.Field field(String name) throws ReflectiveOperationException {
        var field = BeeBreedingAutoController.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private BeeBreedingAutoController visiting(String stage, WalkAndOpenAction walk) throws ReflectiveOperationException {
        var constructor = BeeBreedingAutoController.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var controller = constructor.newInstance();
        var phase = field("phase");
        phase.set(controller, Arrays.stream(phase.getType().getEnumConstants())
                .filter(value -> value.toString().equals(stage)).findFirst().orElseThrow());
        field("activeApiaryPos").set(controller, home);
        field("walkAction").set(controller, walk);
        return controller;
    }
}
