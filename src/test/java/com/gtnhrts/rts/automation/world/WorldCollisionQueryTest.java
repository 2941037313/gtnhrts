package com.gtnhrts.rts.automation.world;

import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.AIR;
import static com.gtnhrts.rts.automation.world.WorldSnapshotContractTest.scope;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.automation.world.fakes.FakeWorldReadSource;
import com.gtnhrts.rts.automation.world.fakes.RecordingSink;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorldCollisionQueryTest {

    @Test
    void collisionsCoverEveryScopedCellInOrderAndUnloadedCellsStayEmptyUnknown() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("collision:world")
                .loadChunk(0, 0).defaultBlock(AIR);
        Box collision = new Box(14.0, 64.0, 14.0, 15.0, 65.0, 15.0);
        Box selection = new Box(14.05, 64.0, 14.05, 14.95, 65.0, 14.95);
        source.setCollision(14, 64, 14, List.of(collision)).setSelection(14, 64, 14, List.of(selection));
        RecordingSink sink = new RecordingSink();
        WorldCollisionQueryImpl query = new WorldCollisionQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), sink);
        var scope = scope(0, 15, 64, 15, 1);

        List<BlockCollision> result = query.collisionsIn(scope, 99L);

        assertEquals(27, result.size());
        assertEquals(new BlockPos(14, 63, 14), result.get(0).pos());
        assertEquals(new BlockPos(16, 65, 16), result.get(26).pos());
        int loaded = 0;
        int unloaded = 0;
        for (BlockCollision cell : result) {
            BlockPos p = cell.pos();
            if (p.x() == 16 || p.z() == 16) {
                unloaded++;
                assertFalse(cell.loaded());
                assertTrue(cell.collisionBoxes().isEmpty());
                assertTrue(cell.selectionBoxes().isEmpty());
            } else {
                loaded++;
                assertTrue(cell.loaded());
                if (p.equals(new BlockPos(14, 64, 14))) {
                    assertEquals(List.of(collision), cell.collisionBoxes());
                    assertEquals(List.of(selection), cell.selectionBoxes());
                } else {
                    assertTrue(cell.collisionBoxes().isEmpty());
                    assertTrue(cell.selectionBoxes().isEmpty());
                }
            }
        }
        assertEquals(12, loaded);
        assertEquals(15, unloaded);
        assertEquals(12, source.readBlockCalls(), "unloaded chunk cells never call readBlock or collision hooks");
        assertFalse(source.readPositions().contains(new BlockPos(16, 64, 14)));
        assertTrue(sink.events().isEmpty(), "unloaded cells are returned as explicit unknown, not read failure");
        assertThrows(UnsupportedOperationException.class, () -> result.add(result.get(0)));
    }

    @Test
    void slabStairsFenceDoorAndWaterBoxesAreReturnedVerbatimAndImmutable() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("collision:shapes")
                .loadChunk(0, 0).defaultBlock(AIR);
        Box slab = new Box(2.0, 64.0, 2.0, 3.0, 64.5, 3.0);
        Box slabSelection = new Box(2.0, 64.0, 2.0, 3.0, 65.0, 3.0);
        Box stairLower = new Box(3.0, 64.0, 2.0, 4.0, 64.5, 3.0);
        Box stairUpper = new Box(3.0, 64.5, 2.5, 4.0, 65.0, 3.0);
        Box fencePost = new Box(4.375, 64.0, 2.375, 4.625, 65.5, 2.625);
        Box fenceArm = new Box(4.0, 64.4, 2.4, 5.0, 64.6, 2.6);
        Box door = new Box(5.0, 64.0, 2.0, 5.1875, 65.0, 3.0);
        source.setCollision(2, 64, 2, List.of(slab)).setSelection(2, 64, 2, List.of(slabSelection));
        source.setCollision(3, 64, 2, List.of(stairLower, stairUpper))
                .setSelection(3, 64, 2, List.of(new Box(3.0, 64.0, 2.0, 4.0, 65.0, 3.0)));
        source.setCollision(4, 64, 2, List.of(fencePost, fenceArm))
                .setSelection(4, 64, 2, List.of(fencePost));
        source.setCollision(5, 64, 2, List.of(door)).setSelection(5, 64, 2, List.of(door));
        // Water cell intentionally has no collision and no selection boxes.
        RecordingSink sink = new RecordingSink();
        WorldCollisionQueryImpl query = new WorldCollisionQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), sink);

        List<BlockCollision> result = query.collisionsIn(scope(0, 4, 64, 4, 2), 5L);

        assertEquals(125, result.size());
        BlockCollision slabCell = at(result, 2, 64, 2);
        assertEquals(List.of(slab), slabCell.collisionBoxes());
        assertEquals(List.of(slabSelection), slabCell.selectionBoxes());
        assertThrows(UnsupportedOperationException.class, () -> slabCell.collisionBoxes().add(slab));
        assertThrows(UnsupportedOperationException.class, () -> slabCell.selectionBoxes().clear());
        assertEquals(List.of(stairLower, stairUpper), at(result, 3, 64, 2).collisionBoxes());
        assertEquals(List.of(fencePost, fenceArm), at(result, 4, 64, 2).collisionBoxes());
        assertEquals(List.of(door), at(result, 5, 64, 2).collisionBoxes());
        BlockCollision water = at(result, 6, 64, 2);
        assertTrue(water.loaded());
        assertTrue(water.collisionBoxes().isEmpty());
        assertTrue(water.selectionBoxes().isEmpty());
        assertTrue(sink.events().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> query.collisionsIn(scope(0, 4, 64, 4, 2), -1L));
        assertThrows(IllegalArgumentException.class, () -> query.collisionsIn(scope(1, 4, 64, 4, 2), 1L));
    }

    @Test
    void unreadableBlockBecomesUnknownCollisionWithOneDiagnosticAndRecoversNextCall() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity("collision:failure")
                .loadChunk(0, 0).defaultBlock(AIR).failBlock(4, 64, 4, true);
        Box staleShape = new Box(4, 64, 4, 5, 65, 5);
        source.setCollision(4, 64, 4, List.of(staleShape)).setSelection(4, 64, 4, List.of(staleShape));
        RecordingSink sink = new RecordingSink();
        WorldCollisionQueryImpl query = new WorldCollisionQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), sink);
        var scope = scope(0, 4, 64, 4, 0);

        List<BlockCollision> failed = query.collisionsIn(scope, 3L);

        assertEquals(1, failed.size());
        BlockCollision unknown = failed.get(0);
        assertFalse(unknown.loaded());
        assertTrue(unknown.collisionBoxes().isEmpty());
        assertTrue(unknown.selectionBoxes().isEmpty());
        assertEquals(new BlockPos(4, 64, 4), unknown.pos());
        assertEquals(1, sink.events().size());
        DiagnosticEvent event = sink.last();
        assertEquals("RTS-INT-007", event.reasonCode());
        assertEquals(Set.of("reason", "dimension", "count", "radius"), event.fields().keySet());
        assertEquals("block-read-failed", event.fields().get("reason"));
        assertEquals("1", event.fields().get("count"));
        assertEquals("0", event.fields().get("radius"));
        assertEquals("WARN", event.severity().name());

        source.failBlock(4, 64, 4, false);
        List<BlockCollision> recovered = query.collisionsIn(scope, 4L);
        assertTrue(recovered.get(0).loaded());
        assertEquals(List.of(staleShape), recovered.get(0).collisionBoxes());
        assertEquals(List.of(staleShape), recovered.get(0).selectionBoxes());
        assertEquals(1, sink.events().size(), "successful later query adds no diagnostic");
    }

    @Test
    void missingWorldFailsClosedBeforeAnyCollisionRead() {
        FakeWorldReadSource source = new FakeWorldReadSource().identity(null).loadChunk(0, 0).defaultBlock(AIR);
        RecordingSink sink = new RecordingSink();
        WorldCollisionQueryImpl query = new WorldCollisionQueryImpl(source, new WorldRevisionTracker(),
                WorldQueryPolicy.standard(), List.of(), sink);
        assertThrows(IllegalStateException.class, () -> query.collisionsIn(scope(0, 0, 64, 0, 0), 1L));
        assertEquals(0, source.readBlockCalls());
        assertNotNull(sink.last());
        assertEquals("no-world", sink.last().fields().get("reason"));
        assertEquals("ERROR", sink.last().severity().name());
    }

    private static BlockCollision at(List<BlockCollision> cells, int x, int y, int z) {
        for (BlockCollision cell : cells) {
            if (cell.pos().equals(new BlockPos(x, y, z))) {
                return cell;
            }
        }
        throw new AssertionError("missing cell " + x + "," + y + "," + z);
    }
}
