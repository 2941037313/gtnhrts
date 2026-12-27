package com.gtnhrts.compat;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkRange;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ClaimedWorkspaceCacheTest {
    @TempDir Path game;
    private final UUID player = UUID.randomUUID();
    private final WorkChunks empty = WorkChunks.following(WorkRange.DEFAULT).withClaims(Set.of());
    private final ClaimSync.Window view = new ClaimSync.Window(0, 0, -1, 4);
    private final BlockPos3 controller = new BlockPos3(3, 65, -6);
    private final BlockPos3 other = new BlockPos3(17, 64, -4);

    private ClaimedWorkspaceCache open() {
        return new ClaimedWorkspaceCache(game, "服务器一", 0, player);
    }

    private void populate() {
        var cache = open();
        var reply = new ClaimSync.Snapshot(empty, view);
        reply.include(true, 0, 0, -1);
        reply.include(false, 0, 1, -1);
        cache.confirm(reply);
        cache.scanned(empty.withClaims(reply.cells), List.of(
                new WorldStation(controller, StationType.GT_MULTIBLOCK, "macerator", "大型蒸汽研磨机", 1, 123, 15),
                WorldStation.craftingStation(other, "工作台")));
    }

    @Test void rejoinRestoresReadOnlyPreviewForTheSamePlayerServerAndDimension() {
        populate();
        var saved = open().display(view);
        assertEquals(1, saved.size());
        assertEquals(controller, saved.get(0).pos);
        assertEquals(StationType.GT_MULTIBLOCK, saved.get(0).type);
        assertEquals("大型蒸汽研磨机", saved.get(0).displayName);
        assertEquals(123, saved.get(0).metaTileId);
        assertEquals(15, saved.get(0).configuredCircuit);
        assertFalse(empty.contains(null, controller));
        assertTrue(new ClaimedWorkspaceCache(game, "服务器二", 0, player).display(view).isEmpty());
        assertTrue(new ClaimedWorkspaceCache(game, "服务器一", -1, player).display(view).isEmpty());
        assertTrue(new ClaimedWorkspaceCache(game, "服务器一", 0, UUID.randomUUID()).display(view).isEmpty());
    }

    @Test void loadingNoChunksPreservesRecordsButARevocationOrConfirmedRemovalClearsThem() {
        populate();
        var cache = open();
        cache.scanned(empty, List.of());
        var away = new ClaimSync.Window(0, 60, -8, 3);
        cache.confirm(new ClaimSync.Snapshot(empty, away));
        assertTrue(open().display(away).isEmpty());
        assertEquals(1, open().display(view).size());
        cache.confirm(new ClaimSync.Snapshot(empty, view));
        assertTrue(open().display(view).isEmpty());
        populate();
        open().scanned(empty.withClaims(Set.of(WorkChunks.Cell.at(controller))), List.of());
        assertTrue(open().display(view).isEmpty());
    }

    @Test void aTruncatedFileDoesNotExposeAPartialListAndCanBeReplaced() throws Exception {
        populate();
        try (var files = Files.walk(game)) {
            var file = files.filter(Files::isRegularFile).findFirst().orElseThrow();
            Files.write(file, new byte[]{0, 1, 2});
        }
        assertTrue(open().display(view).isEmpty());
        populate();
        assertEquals(1, open().display(view).size());
    }
}
