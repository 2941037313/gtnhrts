package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.api.BlockPos3;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VeinLayerCursorTest {
    @Test
    void startsUnderThePlayerAndRechecksTheWholeLayerBeforeDescending() {
        BlockPos3 feet = new BlockPos3(3, 42, 7);
        VeinLayerCursor cursor = new VeinLayerCursor(0, 7, 5, 10, 40, 41, feet);
        for (int pass = 0; pass < 3; pass++) {
            Set<BlockPos3> visited = new HashSet<>();
            int y = pass == 2 ? 40 : 41;
            assertEquals(new BlockPos3(feet.x, y, feet.z), cursor.current());
            for (int i = 0; i < 35; i++) {
                BlockPos3 pos = cursor.current();
                assertEquals(y, pos.y);
                assertTrue(pos.x >= 0 && pos.x < 7 && pos.z >= 5 && pos.z < 10);
                assertTrue(visited.add(pos));
                feet = pos.up();
                cursor.advance(pass == 0 && i == 3, feet);
            }
        }
        assertNull(cursor.current());
    }

    @Test
    void occludedBlockRemainsPendingWhenAnotherFaceCanBeMinedWithoutMoving() {
        BlockPos3 feet = new BlockPos3(633, 42, -646);
        VeinLayerCursor cursor = new VeinLayerCursor(612, 640, -650, -609, 41, 41, feet);
        BlockPos3 original = cursor.current();
        BlockPos3 visible = original.offset(-1, 0, 0);
        assertEquals(feet.down(), original);
        assertTrue(cursor.preferReachable(feet, 5, visible::equals));
        assertEquals(visible, cursor.current());
        cursor.advance(true, feet);
        assertEquals(original, cursor.current());
        assertFalse(cursor.preferReachable(feet, 5, visible::equals));
    }
    @Test
    void retriesDeferredCellsAfterExcavationAndKeepsAnUnfinishedLayer() {
        BlockPos3 feet = new BlockPos3(0, 42, 0);
        VeinLayerCursor cursor = new VeinLayerCursor(0, 2, 0, 1, 40, 41, feet);
        BlockPos3 wall = cursor.current();
        cursor.defer(feet);
        assertNotEquals(wall, cursor.current());
        cursor.advance(true, feet);
        assertEquals(wall, cursor.current());
        cursor.defer(feet);
        cursor.advance(false, feet);
        assertEquals(wall, cursor.blocked());
        assertNull(cursor.current());
    }
    @Test
    void sparseLayersOnlyContainConfirmedOrePairsAndTheirHeadroom() {
        BlockPos3 first = new BlockPos3(1, 40, 1);
        BlockPos3 second = new BlockPos3(2, 41, 2);
        BlockPos3 isolated = new BlockPos3(7, 41, 1);
        Set<BlockPos3> regular = Set.of(first, second, isolated);
        OrePocketSurvey survey = new OrePocketSurvey(0, 9, 0, 4, 39, 42);
        while (!survey.scan(7, (x,y,z) -> regular.contains(new BlockPos3(x,y,z)))) {}
        assertEquals(Set.of(first, second), survey.clustered);
        assertEquals(second, survey.highestNear(first));
        VeinLayerCursor cursor = new VeinLayerCursor(0,9,0,4,39,43,first,survey.clustered);
        Set<BlockPos3> visited = new HashSet<>();
        int lastY = 43;
        while (cursor.current() != null) {
            BlockPos3 pos = cursor.current();
            assertTrue(pos.y <= lastY);
            lastY = pos.y;
            assertTrue(visited.add(pos));
            cursor.advance(false, first);
        }
        assertEquals(Set.of(first, first.up(), second, second.up()), visited);
    }
}
