package com.gtnhrts.features.mining;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.gtnhrts.features.mining.SurfaceOilSearch.*;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceOilSearchTest {
    private final BlockPos3 source = new BlockPos3(-8, 81, -9);
    private final BlockPos3 dry = new BlockPos3(-5,65,-9);

    @Test void outwardSearchUsesOverlappingRingsWithoutRequiringASeedOrNavigatingToOrigin() {
        for (int chunks : new int[]{2,3,6}) {
            var route = turns(source, chunks);
            assertEquals(source.offset(chunks * 16, 0, 0), route.get(0));
            assertEquals(source.offset(RADIUS, 0, -RADIUS), route.get(route.size()-1));
            var previous = source;
            for (var point : route) {
                assertTrue(Math.abs(point.x - source.x) <= RADIUS && Math.abs(point.z - source.z) <= RADIUS);
                assertTrue(point.x == previous.x ^ point.z == previous.z);
                previous = point;
            }
        }
    }

    @Test void followsOilFromTheHighSpoutToTheOnlyDryAccessibleBank() {
        var surface = new Surface() {
            @Override public int oil(int x, int z) {
                if (z != -9 || x < -8 || x > -6) return -1;
                return x == -8 ? 81 : 64;
            }

            @Override public int feet(int x, int z) {
                if (x == -5 && z == -9) return 65;
                return x == -6 && z == -8 ? 79 : -1;
            }
        };
        assertEquals(Set.of(dry), banks(surface, source));
        assertTrue(banks(surface, source.offset(10,0,0)).isEmpty());
        var shore = new Shore(source, banks(surface, source));
        assertTrue(shore.requiresGround());
        assertFalse(shore.isInGoal(source));
        assertEquals(dry, shore.approachFrom(source));
        assertFalse(shore.canFinishAt(stops(true), dry, false));
        assertFalse(shore.canFinishAt(stops(false), dry, true));
        assertFalse(shore.canFinishAt(stops(true), dry.up(1), true));
        assertTrue(shore.canFinishAt(stops(true), dry, true));
    }

    private static Goal.StopView stops(boolean safe) {
        return new Goal.StopView() {
            @Override public boolean blocksSight(int x, int y, int z) { return false; }
            @Override public boolean isDoorway(int x, int y, int z) { return false; }
            @Override public boolean isSafeGround(int x, int y, int z) { return safe; }
        };
    }
}
