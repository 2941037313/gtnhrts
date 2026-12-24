package com.gtnhrts.rts.automation.world;

import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.AIR;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.STONE;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.player;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.scope;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.world.fakes.FakeMachineClassifier;
import com.gtnhrts.rts.automation.world.fakes.FakeWorldReadSource;
import com.gtnhrts.rts.automation.world.fakes.RecordingSink;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class WorldRevisionTest {

    @Test
    void trackerIsMonotonicForFirstObservationIdentityDimensionFingerprintAndInvalidation() {
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        assertEquals(0L, tracker.current());
        assertEquals(1L, tracker.observe("world-a", 0, "fp-1", 5L));
        assertEquals(1L, tracker.observe("world-a", 0, "fp-1", 99L), "same identity/dimension/fingerprint is idempotent");
        assertEquals(2L, tracker.observe("world-a", 0, "fp-2", 100L), "content fingerprint changed");
        assertEquals(3L, tracker.observe("world-a", -1, "fp-2", 101L), "dimension changed");
        assertEquals(4L, tracker.observe("world-b", -1, "fp-2", 102L), "world identity changed");
        assertEquals(5L, tracker.observe("world-a", 0, "fp-1", 103L), "switching back never reuses an old revision");
        assertEquals(6L, tracker.invalidate("manual-edit", 104L));
        assertEquals(6L, tracker.observe("world-a", 0, "fp-1", 105L));
        tracker.onWorldChanged("chunk-event", 106L);
        assertEquals(7L, tracker.current());
        tracker.onWorldChanged("second-event", 107L);
        assertEquals(8L, tracker.current());
        assertThrows(IllegalArgumentException.class, () -> tracker.observe("", 0, "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> tracker.observe("w", 0, "", 1L));
        assertThrows(IllegalArgumentException.class, () -> tracker.observe("w", 0, "fp", -1L));
        assertThrows(IllegalArgumentException.class, () -> tracker.invalidate("", 1L));
        assertThrows(IllegalArgumentException.class, () -> tracker.invalidate("r", -1L));
        assertThrows(NullPointerException.class, () -> tracker.invalidate(null, 1L));
        assertEquals(8L, tracker.current(), "invalid calls do not change revision");
    }

    @Test
    void playerAndEntityMovementDoNotAdvanceRevisionButBlocksTilesAndMachinesDo() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("revision:world")
                .player(player(0, 0, 64, 0)).loadChunk(0, 0).defaultBlock(AIR);
        RecordingSink sink = new RecordingSink();
        AtomicLong tick = new AtomicLong(10L);
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        FakeMachineClassifier classifier = new FakeMachineClassifier();
        WorldQueryImpl query = new WorldQueryImpl(source, tracker, WorldQueryPolicy.standard(),
                List.of(classifier), sink, tick::get);
        var scope = scope(0, 0, 64, 0, 0);

        WorldSnapshot first = query.snapshot(scope);
        assertEquals(1L, first.revision());
        assertEquals(1L, query.revision());
        assertEquals(first.revision(), first.observation().worldRevision());
        assertEquals(first.tick(), first.observation().observedAtTick());
        assertEquals(Confidence.OBSERVED, first.observation().confidence());

        // Only player position/facing/window and entity list change.
        source.player(new RawPlayer(new WorldPos(0, new BlockPos(0, 65, 0)),
                new WorldPos(0, new BlockPos(0, 64, 0)), BlockFace.EAST, false, false, 77L));
        source.addEntity(new RawEntity(new WorldPos(0, new BlockPos(0, 64, 0)),
                new Box(-0.3, 64, -0.3, 0.3, 65.8, 0.3), "minecraft:zombie", false));
        tick.set(11L);
        WorldSnapshot second = query.snapshot(scope);
        assertEquals(1L, second.revision(), "player/entity changes must not bump world revision");
        assertEquals(11L, second.tick());
        assertEquals(BlockFace.EAST, second.player().facing());
        assertEquals(77L, second.player().openWindowId());
        assertTrue(sink.events().isEmpty());

        // Block state/metadata changes.
        source.putBlock(0, 64, 0, new RawBlock("minecraft:stone", "m0", false, true, true, true,
                false, false, Set.of()));
        tick.set(12L);
        WorldSnapshot third = query.snapshot(scope);
        assertEquals(2L, third.revision());
        assertEquals("minecraft:stone", third.blocks().get(0).blockId());

        // Metadata-only change also participates in the fingerprint.
        source.putBlock(0, 64, 0, new RawBlock("minecraft:stone", "m3", false, true, true, true,
                false, false, Set.of()));
        tick.set(13L);
        assertEquals(3L, query.snapshot(scope).revision());

        // Tile observation changes even before any machine classification matches.
        source.addTile(new RawTile(new BlockPos(0, 64, 0), "minecraft:stone", "test:tile", true));
        tick.set(14L);
        assertEquals(4L, query.snapshot(scope).revision());

        // Machine classification result changes fingerprint and yields a machine view.
        classifier.put(0, 64, 0, new MachineObservation("machine:a", 1, TriState.YES, TriState.NO,
                TriState.YES));
        tick.set(15L);
        WorldSnapshot withMachine = query.snapshot(scope);
        assertEquals(5L, withMachine.revision());
        assertEquals(1, withMachine.machines().size());
        assertEquals("machine:a", withMachine.machines().get(0).machineId());

        classifier.put(0, 64, 0, new MachineObservation("machine:a", 2, TriState.YES, TriState.NO,
                TriState.YES));
        tick.set(16L);
        WorldSnapshot changedMachine = query.snapshot(scope);
        assertEquals(6L, changedMachine.revision());
        assertEquals(2, changedMachine.machines().get(0).tier());

        tracker.invalidate("explicit-invalidation", 17L);
        assertEquals(7L, query.revision());
        WorldSnapshot afterInvalidate = query.snapshot(scope);
        assertEquals(7L, afterInvalidate.revision());
        assertEquals(7L, afterInvalidate.observation().worldRevision());
        assertEquals(7L, query.snapshot(scope).revision(), "stable state keeps current revision after invalidation");
    }

    @Test
    void dimensionAndWorldSwitchIncreaseRevisionAndNeverRegressOnReturn() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("dimension:overworld")
                .dimension(0).player(player(0, 0, 64, 0)).loadChunk(0, 0).defaultBlock(STONE);
        AtomicLong tick = new AtomicLong(1L);
        WorldRevisionTracker tracker = new WorldRevisionTracker();
        WorldQueryImpl query = new WorldQueryImpl(source, tracker, WorldQueryPolicy.standard(),
                List.of(), new RecordingSink(), tick::get);

        WorldSnapshot overworld = query.snapshot(scope(0, 0, 64, 0, 0));
        assertEquals(1L, overworld.revision());
        assertEquals(0, overworld.dimension());

        source.identity("dimension:nether").dimension(-1).player(player(-1, 0, 64, 0));
        tick.set(2L);
        WorldSnapshot nether = query.snapshot(scope(-1, 0, 64, 0, 0));
        assertEquals(2L, nether.revision());
        assertEquals(-1, nether.dimension());
        assertEquals(-1, nether.player().feet().dimension());
        assertEquals(2L, nether.observation().worldRevision());

        source.identity("dimension:overworld").dimension(0).player(player(0, 0, 64, 0));
        tick.set(3L);
        WorldSnapshot back = query.snapshot(scope(0, 0, 64, 0, 0));
        assertEquals(3L, back.revision(), "returning to previous world never reuses an older revision");
        assertEquals(3L, back.observation().worldRevision());
        assertEquals(3L, query.revision());

        // Queries sharing the tracker observe the same monotonically increasing revision.
        WorldEntityQueryImpl entities = new WorldEntityQueryImpl(source, tracker,
                WorldQueryPolicy.standard(), new RecordingSink());
        assertEquals(List.of(), entities.entitiesIn(scope(0, 0, 64, 0, 0), 4L));
        assertEquals(3L, query.revision());
        tracker.invalidate("world-unload-event", 5L);
        assertEquals(4L, tracker.current());
        assertEquals(4L, query.revision());
    }
}
