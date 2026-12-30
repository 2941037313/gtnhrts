package com.gtnhrts.features.mining.automation;

import com.gtnhrts.world.BlockPos3;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VeinLayerCursorTest {
    @Test void unreachableOreStaysSkippedDuringGravelCheckAndNextLayerStillOpens() {
        var a = new BlockPos3(1, 41, 0);
        var b = a.offset(1, 0, 0);
        var below = b.offset(0, -1, 0);
        var route = new VeinLayerCursor(Set.of(a, b, below), a);
        route.skip();
        assertEquals(b, route.current());
        route.advance(true);
        assertEquals(b, route.current());
        route.advance(false);
        assertEquals(below, route.current());
        route.skip();
        assertNull(route.current());
        assertNull(route.blocked());
    }

    @Test
    void oneRouteRunsAcrossFormerTileEdgesAndStartsTheNextLayerAtTheNearEnd() {
        BlockPos3 feet = new BlockPos3(2, 42, 0);
        Set<BlockPos3> targets = new HashSet<>();
        for (int x = 2; x <= 5; x++) {
            for (int y = 40; y <= 41; y++) {
                for (int z = 0; z <= 1; z++) targets.add(new BlockPos3(x, y, z));
            }
        }
        VeinLayerCursor route = new VeinLayerCursor(targets, feet);
        int i = 0;
        BlockPos3 previous = feet;
        while (route.current() != null) {
            BlockPos3 pos = route.current();
            assertEquals(i++ < 8 ? 41 : 40, pos.y);
            assertEquals(1, previous.manhattan(pos));
            assertTrue(targets.remove(pos));
            previous = pos;
            route.advance(false);
        }
        assertTrue(targets.isEmpty());
    }

    @Test
    void checksRefillsAndRetriesFromTheOtherEndBeforeReportingAnUnfinishedLayer() {
        BlockPos3 wall = new BlockPos3(0, 41, 0);
        BlockPos3 neighbour = wall.offset(1, 0, 0);
        VeinLayerCursor route = new VeinLayerCursor(Set.of(wall, neighbour, wall.down()), wall);
        route.defer();
        assertEquals(neighbour, route.current());
        route.advance(true);
        assertEquals(neighbour, route.current());
        route.advance(false);
        assertEquals(wall, route.current());
        route.defer();
        assertNull(route.current());
        assertEquals(wall, route.blocked());
    }

    @Test
    void noProgressOnFirstApproachStillGetsARetryBeforeDescending() {
        BlockPos3 first = new BlockPos3(0, 41, 0);
        BlockPos3 second = first.offset(1, 0, 0);
        VeinLayerCursor route = new VeinLayerCursor(Set.of(first, second, first.down()), first);
        for (BlockPos3 pos : List.of(first, second)) {
            assertEquals(pos, route.current());
            route.defer();
        }
        for (BlockPos3 pos : List.of(second, first)) {
            assertEquals(pos, route.current());
            route.advance(false);
        }
        assertEquals(first.down(), route.current());
    }

    @Test
    void plansOnlyConfirmedOreIncludingIsolatedBlocksWithoutClearingTheBarrenGap() {
        OrePocketSurvey survey = new OrePocketSurvey(-5, 10, -3, 3, 37, 42);
        Set<BlockPos3> ores = Set.of(new BlockPos3(-5,38,-1), new BlockPos3(-4,38,-1),
                new BlockPos3(3,41,0), new BlockPos3(4,42,0), new BlockPos3(8,40,0));
        while (!survey.scan(7, (x,y,z) -> ores.contains(new BlockPos3(x,y,z)))) {}
        VeinLayerCursor route = survey.planRoute(new BlockPos3(-4, 42, 0));
        Set<BlockPos3> visited = new HashSet<>();
        int lastY = Integer.MAX_VALUE;
        while (route.current() != null) {
            BlockPos3 pos = route.current();
            assertTrue(visited.add(pos));
            assertTrue(pos.y <= lastY);
            assertTrue(ores.contains(pos));
            lastY = pos.y;
            route.advance(false);
        }
        assertEquals(ores, visited);
    }
}
