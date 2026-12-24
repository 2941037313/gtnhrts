package com.gtnhrts.rts.automation.world;

import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.STONE;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.player;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.scope;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.world.fakes.FakeMachineClassifier;
import com.gtnhrts.rts.automation.world.fakes.FakeWorldReadSource;
import com.gtnhrts.rts.automation.world.fakes.RecordingSink;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorldEntityQueryTest {

    @Test
    void entitiesInReturnsOnlyLoadedInScopeOccupancySortedWithoutNamesOrIds() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("entities:world")
                .dimension(0).loadChunk(0, 0);
        RawEntity playerEntity = new RawEntity(new WorldPos(0, new BlockPos(1, 64, 1)),
                new Box(0.7, 64.0, 0.7, 1.3, 65.8, 1.3), "minecraft:player", true);
        RawEntity alpha = new RawEntity(new WorldPos(0, new BlockPos(1, 64, 1)),
                new Box(0.8, 64.0, 0.8, 1.2, 64.9, 1.2), "test:alpha", false);
        RawEntity zombieA = new RawEntity(new WorldPos(0, new BlockPos(2, 64, 2)),
                new Box(1.7, 64.0, 1.7, 2.3, 65.95, 2.3), "minecraft:zombie", false);
        RawEntity zombieB = new RawEntity(new WorldPos(0, new BlockPos(2, 64, 2)),
                new Box(1.8, 64.0, 1.8, 2.2, 65.5, 2.2), "minecraft:zombie", false);
        RawEntity unloaded = new RawEntity(new WorldPos(0, new BlockPos(16, 64, 0)),
                new Box(16, 64, 0, 17, 66, 1), "test:unloaded-chunk", false);
        RawEntity wrongDimension = new RawEntity(new WorldPos(-1, new BlockPos(1, 64, 1)),
                new Box(0.7, 64, 0.7, 1.3, 66, 1.3), "test:other-dimension", false);
        RawEntity tooHigh = new RawEntity(new WorldPos(0, new BlockPos(1, 100, 1)),
                new Box(0.7, 100, 0.7, 1.3, 102, 1.3), "test:out-of-y", false);
        RawEntity outOfScope = new RawEntity(new WorldPos(0, new BlockPos(100, 64, 0)),
                new Box(100, 64, 0, 101, 66, 1), "test:out-of-scope", false);
        source.setEntities(List.of(zombieA, unloaded, playerEntity, tooHigh, alpha, wrongDimension,
                zombieB, outOfScope));
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        RecordingSink sink = new RecordingSink();
        WorldEntityQueryImpl query = new WorldEntityQueryImpl(source, tracker,
                WorldQueryPolicy.standard(), List.of(new FakeMachineClassifier()), sink);
        var scope = scope(0, 0, 64, 0, 16);

        List<EntityOccupancy> result = query.entitiesIn(scope, 55L);

        assertEquals(List.of(
                new EntityOccupancy(new WorldPos(0, new BlockPos(1, 64, 1)),
                        new Box(0.7, 64.0, 0.7, 1.3, 65.8, 1.3), "minecraft:player", true),
                new EntityOccupancy(new WorldPos(0, new BlockPos(1, 64, 1)),
                        new Box(0.8, 64.0, 0.8, 1.2, 64.9, 1.2), "test:alpha", false),
                new EntityOccupancy(new WorldPos(0, new BlockPos(2, 64, 2)),
                        new Box(1.7, 64.0, 1.7, 2.3, 65.95, 2.3), "minecraft:zombie", false),
                new EntityOccupancy(new WorldPos(0, new BlockPos(2, 64, 2)),
                        new Box(1.8, 64.0, 1.8, 2.2, 65.5, 2.2), "minecraft:zombie", false)),
                result);
        assertEquals(1, result.get(0).anchor().pos().x());
        assertEquals("minecraft:player", result.get(0).typeId());
        assertTrue(result.get(0).player());
        assertFalse(result.get(1).player());
        assertThrows(UnsupportedOperationException.class, () -> result.add(result.get(0)));
        assertEquals(1, source.entityReadCalls());
        assertEquals(0, source.readBlockCalls(), "entity query never reads blocks");
        assertTrue(sink.events().isEmpty());

        // Live query: no caching, each call reads the source again.
        source.setEntities(List.of(zombieA));
        assertEquals(List.of(new EntityOccupancy(new WorldPos(0, new BlockPos(2, 64, 2)),
                new Box(1.7, 64.0, 1.7, 2.3, 65.95, 2.3), "minecraft:zombie", false)),
                query.entitiesIn(scope, 56L));
        assertEquals(2, source.entityReadCalls());
        assertThrows(IllegalArgumentException.class, () -> query.entitiesIn(scope, -1L));
        assertThrows(IllegalArgumentException.class, () -> query.entitiesIn(scope(1, 0, 64, 0, 16), 56L));
        assertEquals(2, source.entityReadCalls(), "invalid tick/dimension throws before reading entities");
    }

    @Test
    void tilesInReturnsLoadedStableTileIdentitySortedByPosition() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("tiles:world")
                .dimension(0).loadChunk(0, 0);
        RawTile chest = new RawTile(new BlockPos(2, 64, 2), "minecraft:chest",
                "net.minecraft.tileentity.TileEntityChest", true);
        RawTile furnace = new RawTile(new BlockPos(1, 65, 1), "minecraft:furnace",
                "net.minecraft.tileentity.TileEntityFurnace", true);
        RawTile mechanism = new RawTile(new BlockPos(0, 64, 0), "minecraft:stone", "test:mechanism", false);
        RawTile unloadedChunk = new RawTile(new BlockPos(16, 64, 0), "minecraft:chest", "test:unloaded", true);
        RawTile outOfScope = new RawTile(new BlockPos(100, 64, 0), "minecraft:chest", "test:far", true);
        RawTile above = new RawTile(new BlockPos(0, 100, 0), "minecraft:chest", "test:high", true);
        source.setTiles(List.of(chest, unloadedChunk, mechanism, outOfScope, furnace, above));
        RecordingSink sink = new RecordingSink();
        WorldTileEntityQueryImpl query = new WorldTileEntityQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), sink);
        var scope = scope(0, 0, 64, 0, 16);

        List<TileEntityIdentity> result = query.tilesIn(scope, 77L);

        assertEquals(List.of(
                new TileEntityIdentity(new BlockPos(0, 64, 0), "minecraft:stone", "test:mechanism", false),
                new TileEntityIdentity(new BlockPos(1, 65, 1), "minecraft:furnace",
                        "net.minecraft.tileentity.TileEntityFurnace", true),
                new TileEntityIdentity(new BlockPos(2, 64, 2), "minecraft:chest",
                        "net.minecraft.tileentity.TileEntityChest", true)), result);
        assertThrows(UnsupportedOperationException.class, () -> result.clear());
        assertEquals(1, source.tileReadCalls());
        assertEquals(0, source.readBlockCalls(), "tile query reads only identities, never block/inventory content");
        assertTrue(sink.events().isEmpty());
        source.setTiles(List.of(mechanism));
        assertEquals(1, query.tilesIn(scope, 78L).size(), "no caching across calls");
        assertEquals(2, source.tileReadCalls());
        assertThrows(IllegalArgumentException.class, () -> query.tilesIn(scope, -2L));
    }

    @Test
    void snapshotClassifiesOnlyTilesInLoadedChunks() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 15, 64, 15))
                .loadChunk(0, 0).defaultBlock(STONE);
        RawTile loadedTile = new RawTile(new BlockPos(14, 64, 14), "minecraft:stone", "test:loaded", true);
        RawTile unloadedTile = new RawTile(new BlockPos(16, 64, 14), "minecraft:stone", "test:ghost", true);
        source.setTiles(List.of(unloadedTile, loadedTile));
        FakeMachineClassifier classifier = new FakeMachineClassifier()
                .put(14, 64, 14, new MachineObservation("machine:loaded", 1, TriState.YES, TriState.YES,
                        TriState.YES))
                .put(16, 64, 14, new MachineObservation("machine:ghost", 1, TriState.YES, TriState.YES,
                        TriState.YES));
        RecordingSink sink = new RecordingSink();
        WorldQueryImpl query = new WorldQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(classifier), sink, () -> 31L);

        WorldSnapshot snapshot = query.snapshot(scope(0, 15, 64, 15, 1));

        assertEquals(1, snapshot.machines().size());
        assertEquals("machine:loaded", snapshot.machines().get(0).machineId());
        assertEquals(new WorldPos(0, new BlockPos(14, 64, 14)), snapshot.machines().get(0).pos());
        assertEquals(List.of(new BlockPos(14, 64, 14)), classifier.calls(),
                "unloaded-chunk tile is never classified and never forces loading");
        assertTrue(sink.events().stream().noneMatch(e -> e.fields().containsValue("classifier-failed")));
    }

    @Test
    void queriesWithMissingWorldFailClosedWith007BeforeReadingRawLists() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity(null).loadChunk(0, 0);
        RecordingSink entitySink = new RecordingSink();
        WorldEntityQueryImpl entities = new WorldEntityQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), entitySink);
        var scope = scope(0, 0, 64, 0, 0);
        assertThrows(IllegalStateException.class, () -> entities.entitiesIn(scope, 1L));
        assertEquals(0, source.entityReadCalls());
        DiagnosticEvent event = entitySink.last();
        assertEquals("RTS-INT-007", event.reasonCode());
        assertEquals("no-world", event.fields().get("reason"));
        assertEquals("ERROR", event.severity().name());

        RecordingSink tileSink = new RecordingSink();
        WorldTileEntityQueryImpl tiles = new WorldTileEntityQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), tileSink);
        assertThrows(IllegalStateException.class, () -> tiles.tilesIn(scope, 1L));
        assertEquals(0, source.tileReadCalls());
        assertEquals("no-world", tileSink.last().fields().get("reason"));
        assertEquals(Set.of("reason", "dimension", "count", "radius"), tileSink.last().fields().keySet());
    }

    @Test
    void queryCountsBeyondPolicyLimitsAreExplicitErrorsNotTruncation() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("counts:world").loadChunk(0, 0);
        source.setEntities(List.of(
                new RawEntity(new WorldPos(0, new BlockPos(1, 64, 1)), new Box(1, 64, 1, 2, 65, 2),
                        "test:a", false),
                new RawEntity(new WorldPos(0, new BlockPos(2, 64, 2)), new Box(2, 64, 2, 3, 65, 3),
                        "test:b", false)));
        source.setTiles(List.of(
                new RawTile(new BlockPos(1, 64, 1), "minecraft:stone", "test:a", true),
                new RawTile(new BlockPos(2, 64, 2), "minecraft:stone", "test:b", true)));
        WorldQueryPolicy oneEach = new WorldQueryPolicy(16, 40000, 1, 1);
        var scope = scope(0, 0, 64, 0, 16);
        RecordingSink sink = new RecordingSink();
        assertThrows(IllegalArgumentException.class, () -> new WorldEntityQueryImpl(source,
                new WorldRevisionTracker(), oneEach, List.of(), sink).entitiesIn(scope, 1L));
        assertThrows(IllegalArgumentException.class, () -> new WorldTileEntityQueryImpl(source,
                new WorldRevisionTracker(), oneEach, sink).tilesIn(scope, 1L));
        assertTrue(sink.events().isEmpty());
    }

    private static RawEntity zombieA2() {
        return new RawEntity(new WorldPos(0, new BlockPos(2, 64, 2)),
                new Box(1.7, 64, 1.7, 2.3, 65.95, 2.3), "minecraft:zombie", false);
    }
}
