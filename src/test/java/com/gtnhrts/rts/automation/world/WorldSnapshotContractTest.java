package com.gtnhrts.rts.automation.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.world.fakes.FakeWorldReadSource;
import com.gtnhrts.rts.automation.world.fakes.RecordingSink;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class WorldSnapshotContractTest {

    static final RawBlock AIR = new RawBlock("minecraft:air", "m0", true, false, false, false, true,
            true, Set.of(BlockStateKeys.TAG_AIR, BlockStateKeys.TAG_REPLACEABLE));
    static final RawBlock STONE = new RawBlock("minecraft:stone", "m0", false, true, true, true, false,
            false, Set.of());

    static RawPlayer player(int dimension, int x, int y, int z) {
        return new RawPlayer(new WorldPos(dimension, new BlockPos(x, y + 1, z)),
                new WorldPos(dimension, new BlockPos(x, y, z)), BlockFace.NORTH, true, true, 12L);
    }

    static ViewScope scope(int dimension, int x, int y, int z, int radius) {
        return new ViewScope(dimension, new WorldPos(dimension, new BlockPos(x, y, z)), radius);
    }

    @Test
    void loadedAirIsObservedAsExplicitAirWithOverallObservation() {
        FakeWorldReadSource source = new FakeWorldReadSource()
                .identity("contract:overworld").player(player(0, 0, 64, 0))
                .loadChunk(0, 0).defaultBlock(AIR);
        RecordingSink sink = new RecordingSink();
        AtomicLong tick = new AtomicLong(42L);
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        WorldQuery query = new WorldQueryImpl(source, tracker, WorldQueryPolicy.standard(),
                List.of(), sink, tick::get);

        WorldSnapshot snapshot = query.snapshot(scope(0, 0, 64, 0, 0));

        Observation observed = new Observation(42L, 1L, "world.live", Confidence.OBSERVED);
        assertEquals(1L, snapshot.revision());
        assertEquals(1L, query.revision());
        assertEquals(0, snapshot.dimension());
        assertEquals(42L, snapshot.tick());
        assertEquals(observed, snapshot.observation());
        assertEquals(new PlayerView(new WorldPos(0, new BlockPos(0, 65, 0)),
                new WorldPos(0, new BlockPos(0, 64, 0)), BlockFace.NORTH, true, true, 12L),
                snapshot.player());
        assertEquals(List.of(new BlockView(new BlockPos(0, 64, 0), "minecraft:air", "m0", true,
                true, false, false, false, true, Set.of("rts:air", "rts:replaceable"), observed)),
                snapshot.blocks());
        assertTrue(snapshot.machines().isEmpty());
        assertEquals(observed, snapshot.blocks().get(0).observation());
        assertEquals(1, source.readBlockCalls());
        assertEquals(1, source.tileReadCalls());
        assertEquals(0, source.entityReadCalls(), "snapshot does not read entities");
        assertTrue(sink.events().isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.blocks().add(snapshot.blocks().get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.blocks().get(0).tags().add("rts:liquid"));
    }

    @Test
    void solidRawFlagsAreCarriedWithoutReinterpretingMetadata() {
        RawBlock rawStone = new RawBlock("minecraft:stone", "m3", false, true, true, true, false, false,
                Set.of("custom:opaque-hint"));
        FakeWorldReadSource source = new FakeWorldReadSource()
                .player(player(0, 1, 64, 1)).loadChunk(0, 0).defaultBlock(rawStone);
        RecordingSink sink = new RecordingSink();
        WorldSnapshot snapshot = new WorldQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), sink, () -> 7L).snapshot(scope(0, 1, 64, 1, 0));
        BlockView view = snapshot.blocks().get(0);
        assertTrue(view.loaded());
        assertEquals("minecraft:stone", view.blockId());
        assertEquals("m3", view.stateKey());
        assertFalse(view.passable());
        assertTrue(view.standable());
        assertTrue(view.blocksSight());
        assertTrue(view.canBreak());
        assertFalse(view.canPlace());
        assertEquals(Set.of("custom:opaque-hint"), view.tags());
        assertEquals(snapshot.observation(), view.observation());
    }

    @Test
    void missingWorldOrPlayerFailsClosedWith007AndDoesNotAdvanceRevision() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity(null).player(player(0, 0, 64, 0))
                .loadChunk(0, 0).defaultBlock(AIR);
        RecordingSink sink = new RecordingSink();
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        WorldQuery query = new WorldQueryImpl(source, tracker, WorldQueryPolicy.standard(),
                List.of(), sink, () -> 5L);
        ViewScope scope = scope(0, 0, 64, 0, 0);

        IllegalStateException noWorld = assertThrows(IllegalStateException.class, () -> query.snapshot(scope));
        assertTrue(noWorld.getMessage().contains("RTS-INT-007"));
        assertEquals(0L, tracker.current());
        assertEquals(0, source.readBlockCalls());
        assertEquals(0, source.tileReadCalls());
        assertEquals(1, sink.events().size());
        assertDiagnostic(sink.last(), "no-world", 0, 0, "ERROR");

        source.identity("contract:overworld").player(null);
        sink.clear();
        IllegalStateException noPlayer = assertThrows(IllegalStateException.class, () -> query.snapshot(scope));
        assertTrue(noPlayer.getMessage().contains("RTS-INT-007"));
        assertEquals(0L, tracker.current());
        assertEquals(0, source.readBlockCalls());
        assertEquals(0, source.tileReadCalls());
        assertEquals(1, sink.events().size());
        assertDiagnostic(sink.last(), "no-player", 0, 0, "ERROR");

        source.player(player(0, 0, 64, 0));
        sink.clear();
        assertEquals(1L, query.snapshot(scope).revision());
        source.player(null);
        assertThrows(IllegalStateException.class, () -> query.snapshot(scope));
        assertEquals(1L, tracker.current(), "failed observation must not advance revision");
        assertDiagnostic(sink.last(), "no-player", 0, 0, "ERROR");
    }

    @Test
    void playerAndActorValuesStayOutOfDiagnosticFields() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity(null).player(player(0, 0, 64, 0));
        RecordingSink sink = new RecordingSink();
        WorldQuery query = new WorldQueryImpl(source, new WorldRevisionTracker(), WorldQueryPolicy.standard(),
                List.of(), sink, () -> 0L);
        assertThrows(IllegalStateException.class, () -> query.snapshot(scope(0, 0, 64, 0, 3)));
        DiagnosticEvent event = sink.last();
        assertEquals("RTS-INT-007", event.reasonCode());
        assertEquals("automation.world", event.moduleId());
        assertEquals(0L, event.seq());
        assertEquals(0L, event.atMs());
        assertEquals(Set.of("reason", "dimension", "count", "radius"), event.fields().keySet());
        assertEquals("no-world", event.fields().get("reason"));
        assertEquals("0", event.fields().get("dimension"));
        assertEquals("0", event.fields().get("count"));
        assertEquals("3", event.fields().get("radius"));
        assertFalse(event.fields().toString().contains("test:world"));
        assertFalse(event.fields().toString().contains("64"));
    }

    @Test
    void rawValueObjectsRejectInvalidInputsAndCopyCollections() {
        Set<String> mutableTags = new LinkedHashSet<>(List.of("rts:replaceable"));
        RawBlock raw = new RawBlock("minecraft:air", "m0", true, false, false, false, true, true,
                mutableTags);
        mutableTags.add("mutated");
        assertEquals(Set.of("rts:replaceable"), raw.tags());
        assertThrows(UnsupportedOperationException.class, () -> raw.tags().add("x"));
        assertThrows(IllegalArgumentException.class, () -> new RawBlock("", "m0", true, false, false,
                false, false, false, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new RawPlayer(new WorldPos(0, new BlockPos(0, 0, 0)),
                new WorldPos(0, new BlockPos(0, 0, 0)), BlockFace.UP, false, false, 0L));
        assertThrows(IllegalArgumentException.class, () -> new RawPlayer(new WorldPos(0, new BlockPos(0, 0, 0)),
                new WorldPos(0, new BlockPos(0, 0, 0)), BlockFace.NORTH, false, false, -1L));
        assertThrows(IllegalArgumentException.class, () -> new Box(Double.NaN, 0, 0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Box(0, 0, 0, -1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new MachineObservation("machine", -1,
                com.gtnhrts.rts.api.world.TriState.UNKNOWN, com.gtnhrts.rts.api.world.TriState.UNKNOWN,
                com.gtnhrts.rts.api.world.TriState.UNKNOWN));
        assertThrows(IllegalArgumentException.class, () -> new BlockCollision(new BlockPos(0, 0, 0), false,
                List.of(new Box(0, 0, 0, 1, 1, 1)), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new WorldQueryPolicy(0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorldQueryPolicy(1, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorldQueryPolicy(1, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorldQueryPolicy(1, 1, 1, 0));
    }

    private static void assertDiagnostic(DiagnosticEvent event, String reason, int dimension, int count,
            String severity) {
        assertEquals("RTS-INT-007", event.reasonCode());
        assertEquals(severity, event.severity().name());
        assertEquals("automation.world", event.moduleId());
        assertEquals(Set.of("reason", "dimension", "count", "radius"), event.fields().keySet());
        assertEquals(reason, event.fields().get("reason"));
        assertEquals(Integer.toString(dimension), event.fields().get("dimension"));
        assertEquals(Integer.toString(count), event.fields().get("count"));
    }
}
