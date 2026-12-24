package com.gtnhrts.rts.automation.world;

import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.AIR;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.STONE;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.player;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.scope;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.MachineView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.world.fakes.FakeMachineClassifier;
import com.gtnhrts.rts.automation.world.fakes.FakeWorldReadSource;
import com.gtnhrts.rts.automation.world.fakes.RecordingSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class WorldSnapshotBoundsTest {

    @Test
    void inclusiveScopeIsClippedToHeightAndBlocksAreOrderedByXThenYThenZ() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 16, 1, 0))
                .defaultBlock(AIR);
        for (int cx = 0; cx <= 1; cx++) {
            for (int cz = -1; cz <= 0; cz++) {
                source.loadChunk(cx, cz);
            }
        }
        RecordingSink sink = new RecordingSink();
        WorldSnapshot snapshot = new WorldSnapshotImplHelper(source, sink, new AtomicLong(9L)).snapshot(scope(0, 16, 1, 0, 2));

        // x 14..18 (5), y clipped to 0..3 (4), z -2..2 (5) => 100 cells.
        assertEquals(100, snapshot.blocks().size());
        assertEquals(new BlockPos(14, 0, -2), snapshot.blocks().get(0).pos());
        assertEquals(new BlockPos(18, 3, 2), snapshot.blocks().get(99).pos());
        List<BlockPos> expected = new ArrayList<>();
        for (int x = 14; x <= 18; x++) {
            for (int y = 0; y <= 3; y++) {
                for (int z = -2; z <= 2; z++) {
                    expected.add(new BlockPos(x, y, z));
                }
            }
        }
        List<BlockPos> actual = new ArrayList<>();
        for (BlockView view : snapshot.blocks()) {
            actual.add(view.pos());
            assertTrue(view.loaded());
            assertTrue(view.passable());
            assertFalse(view.standable());
            assertEquals(Confidence.OBSERVED, view.observation().confidence());
        }
        assertEquals(expected, actual);
        assertEquals(100, source.readBlockCalls());
        assertTrue(sink.events().isEmpty());

        // Top of the world is clipped at y=255: x -1..1 (3) * y 254..255 (2) * z -1..1 (3) = 18.
        FakeWorldReadSource topSource = new FakeWorldReadSource().player(player(0, 0, 255, 0))
                .defaultBlock(AIR).loadChunk(-1, -1).loadChunk(-1, 0).loadChunk(0, -1).loadChunk(0, 0);
        WorldSnapshot top = new WorldSnapshotImplHelper(topSource, new RecordingSink(), new AtomicLong(10L))
                .snapshot(scope(0, 0, 255, 0, 1));
        assertEquals(18, top.blocks().size());
        assertEquals(new BlockPos(-1, 254, -1), top.blocks().get(0).pos());
        assertEquals(new BlockPos(1, 255, 1), top.blocks().get(17).pos());
    }

    @Test
    void oversizedScopeWrongDimensionAndBadPolicyThrowBeforeAnyRead() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 0, 64, 0))
                .loadChunk(0, 0).loadChunk(-1, -1).loadChunk(-1, 0).loadChunk(0, -1).defaultBlock(AIR);
        RecordingSink sink = new RecordingSink();
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        WorldQueryPolicy tight = new WorldQueryPolicy(1, 8, 1, 1);
        WorldQueryImpl query = new WorldQueryImpl(source, tracker, tight, List.of(), sink, () -> 0L);
        // radius 1 volume 27 > maxBlocks 8
        assertThrows(IllegalArgumentException.class, () -> query.snapshot(scope(0, 0, 64, 0, 1)));
        // radius 2 > maxRadius 1
        assertThrows(IllegalArgumentException.class, () -> query.snapshot(scope(0, 0, 64, 0, 2)));
        // dimension mismatch
        assertThrows(IllegalArgumentException.class, () -> query.snapshot(scope(1, 0, 64, 0, 0)));
        assertEquals(0, source.readBlockCalls());
        assertEquals(0, source.tileReadCalls());
        assertEquals(0, source.entityReadCalls());
        assertEquals(0L, tracker.current());
        assertTrue(sink.events().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new ViewScope(0, new WorldPos(0, new BlockPos(0, 0, 0)), -1));
        // radius 0 fits the policy and still works.
        assertEquals(1L, query.snapshot(scope(0, 0, 64, 0, 0)).revision());
        assertEquals(1, source.readBlockCalls());
    }

    @Test
    void unloadedChunksAreExplicitUnknownPlaceholdersWithoutBlockReads() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 15, 64, 15))
                .loadChunk(0, 0).defaultBlock(AIR);
        RecordingSink sink = new RecordingSink();
        AtomicLong tick = new AtomicLong(64L);
        WorldQuery query = new WorldQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), sink, tick::get);
        ViewScope scope = scope(0, 15, 64, 15, 1);

        WorldSnapshot snapshot = query.snapshot(scope);

        assertEquals(27, snapshot.blocks().size());
        assertEquals("world.partial", snapshot.observation().source());
        assertEquals(Confidence.UNKNOWN, snapshot.observation().confidence());
        assertEquals(1L, snapshot.observation().worldRevision());
        int loaded = 0;
        int unloaded = 0;
        for (BlockView view : snapshot.blocks()) {
            BlockPos p = view.pos();
            if (p.x() == 16 || p.z() == 16) {
                unloaded++;
                assertFalse(view.loaded());
                assertEquals("", view.blockId());
                assertEquals("", view.stateKey());
                assertFalse(view.passable());
                assertFalse(view.standable());
                assertFalse(view.blocksSight());
                assertFalse(view.canBreak());
                assertFalse(view.canPlace());
                assertEquals(Set.of("rts:unloaded"), view.tags());
                assertEquals(new Observation(64L, 1L, "world.unloaded", Confidence.UNKNOWN),
                        view.observation());
                assertFalse(source.readPositions().contains(p), "unloaded cells must never call readBlock");
            } else {
                loaded++;
                assertTrue(view.loaded());
                assertEquals("minecraft:air", view.blockId());
                assertEquals(snapshot.observation(), view.observation());
            }
        }
        assertEquals(12, loaded);
        assertEquals(15, unloaded);
        assertEquals(12, source.readBlockCalls());
        assertEquals(1, sink.events().size());
        assertDiagnostic(sink.last(), "unloaded-chunk", 0, 15, 1, "WARN");

        tick.set(65L);
        WorldSnapshot again = query.snapshot(scope);
        assertEquals(1L, again.revision(), "same partial content keeps revision stable");
        assertEquals(65L, again.tick());
        assertEquals(24, source.readBlockCalls());
        assertEquals(2, sink.events().size());
    }

    @Test
    void singleBlockReadFailureIsolatedAndRecoversOnLaterSnapshot() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 4, 64, 4))
                .loadChunk(0, 0).defaultBlock(STONE).failBlock(4, 64, 4, true);
        RecordingSink sink = new RecordingSink();
        AtomicLong tick = new AtomicLong(7L);
        WorldQuery query = new WorldQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), sink, tick::get);
        ViewScope scope = scope(0, 4, 64, 4, 1);

        WorldSnapshot partial = query.snapshot(scope);
        assertEquals(27, partial.blocks().size());
        assertEquals(27, source.readBlockCalls());
        assertEquals("world.partial", partial.observation().source());
        assertEquals(Confidence.UNKNOWN, partial.observation().confidence());
        assertEquals(1, sink.events().size());
        assertDiagnostic(sink.last(), "block-read-failed", 0, 1, 1, "WARN");
        int failed = 0;
        for (BlockView view : partial.blocks()) {
            if (view.pos().equals(new BlockPos(4, 64, 4))) {
                failed++;
                assertFalse(view.loaded());
                assertEquals("", view.blockId());
                assertEquals("", view.stateKey());
                assertEquals(Set.of("rts:read-failed"), view.tags());
                assertFalse(view.passable());
                assertEquals(new Observation(7L, 1L, "world.read-failed", Confidence.UNKNOWN),
                        view.observation());
            } else {
                assertTrue(view.loaded());
                assertEquals("minecraft:stone", view.blockId());
                assertEquals(partial.observation(), view.observation(), "loaded cells in a partial snapshot are UNKNOWN");
            }
        }
        assertEquals(1, failed);

        source.failBlock(4, 64, 4, false);
        tick.set(8L);
        sink.clear();
        WorldSnapshot recovered = query.snapshot(scope);
        assertEquals(2L, recovered.revision(), "content change from failed placeholder to real block increments revision");
        assertEquals("world.live", recovered.observation().source());
        assertEquals(Confidence.OBSERVED, recovered.observation().confidence());
        assertTrue(recovered.blocks().stream().allMatch(BlockView::loaded));
        assertTrue(sink.events().isEmpty());
    }

    @Test
    void classifierExceptionSkipsOnlyThatTileEmitsOneDiagnosticAndClearsOnNextSnapshot() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 4, 64, 4))
                .loadChunk(0, 0).defaultBlock(STONE);
        source.addTile(new RawTile(new BlockPos(5, 64, 5), "minecraft:stone", "test:unclaimed", true));
        source.addTile(new RawTile(new BlockPos(4, 64, 4), "minecraft:stone", "test:failing", true));
        source.addTile(new RawTile(new BlockPos(3, 64, 3), "minecraft:stone", "test:good", true));
        MachineObservation good = new MachineObservation("gregtech:ebf", 2, TriState.YES, TriState.NO,
                TriState.YES);
        FakeMachineClassifier classifier = new FakeMachineClassifier()
                .put(3, 64, 3, good).failAt(4, 64, 4);
        RecordingSink sink = new RecordingSink();
        AtomicLong tick = new AtomicLong(11L);
        WorldQuery query = new WorldQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(classifier), sink, tick::get);
        ViewScope scope = scope(0, 4, 64, 4, 1);

        WorldSnapshot partial = query.snapshot(scope);

        assertEquals("world.partial", partial.observation().source());
        assertEquals(Confidence.UNKNOWN, partial.observation().confidence());
        assertEquals(1, partial.machines().size());
        MachineView machine = partial.machines().get(0);
        assertEquals(new WorldPos(0, new BlockPos(3, 64, 3)), machine.pos());
        assertEquals("gregtech:ebf", machine.machineId());
        assertEquals(2, machine.tier());
        assertEquals(TriState.YES, machine.formed());
        assertEquals(TriState.NO, machine.maintenanceDue());
        assertEquals(TriState.YES, machine.powered());
        assertEquals(partial.observation(), machine.observation());
        assertEquals(1, sink.events().size());
        DiagnosticEvent event = sink.events().get(0);
        assertEquals("RTS-INT-007", event.reasonCode());
        assertEquals("classifier-failed", event.fields().get("reason"));
        assertEquals("1", event.fields().get("count"));
        assertEquals(Set.of("reason", "dimension", "count", "radius"), event.fields().keySet());
        assertEquals(List.of(new BlockPos(3, 64, 3), new BlockPos(4, 64, 4), new BlockPos(5, 64, 5)),
                classifier.calls(), "tiles are classified in stable position order; failure skips rest for that tile");
        assertEquals(11L, classifier.ticks().get(0));

        classifier.clearFailures();
        sink.clear();
        tick.set(12L);
        WorldSnapshot live = query.snapshot(scope);
        assertEquals("world.live", live.observation().source());
        assertEquals(Confidence.OBSERVED, live.observation().confidence());
        assertEquals(1, live.machines().size());
        assertEquals(live.observation(), live.machines().get(0).observation());
        assertTrue(sink.events().isEmpty());
    }

    @Test
    void exceedingMaxTilesIsExplicitErrorNotTruncation() {
        FakeWorldReadSource source = new FakeWorldReadSource().player(player(0, 4, 64, 4))
                .loadChunk(0, 0).defaultBlock(STONE);
        source.addTile(new RawTile(new BlockPos(3, 64, 3), "minecraft:stone", "test:a", true));
        source.addTile(new RawTile(new BlockPos(4, 64, 4), "minecraft:stone", "test:b", true));
        WorldQueryPolicy policy = new WorldQueryPolicy(16, 40000, 512, 1);
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        RecordingSink sink = new RecordingSink();
        WorldQueryImpl query = new WorldQueryImpl(source, tracker, policy, List.of(), sink, () -> 1L);
        assertThrows(IllegalArgumentException.class, () -> query.snapshot(scope(0, 4, 64, 4, 1)));
        assertEquals(0L, tracker.current());
        assertTrue(sink.events().isEmpty());
    }

    private static void assertDiagnostic(DiagnosticEvent event, String reason, int dimension, int count,
            int radius, String severity) {
        assertEquals("RTS-INT-007", event.reasonCode());
        assertEquals(severity, event.severity().name());
        assertEquals("automation.world", event.moduleId());
        assertEquals(Set.of("reason", "dimension", "count", "radius"), event.fields().keySet());
        assertEquals(reason, event.fields().get("reason"));
        assertEquals(Integer.toString(dimension), event.fields().get("dimension"));
        assertEquals(Integer.toString(count), event.fields().get("count"));
        assertEquals(Integer.toString(radius), event.fields().get("radius"));
    }

    private static final class WorldSnapshotImplHelper {
        private final WorldQueryImpl delegate;

        WorldSnapshotImplHelper(FakeWorldReadSource source, RecordingSink sink, AtomicLong tick) {
            this.delegate = new WorldQueryImpl(source, new WorldRevisionTracker(),
                    WorldQueryPolicy.standard(), List.of(), sink, tick::get);
        }

        WorldSnapshot snapshot(ViewScope scope) {
            return delegate.snapshot(scope);
        }
    }
}
