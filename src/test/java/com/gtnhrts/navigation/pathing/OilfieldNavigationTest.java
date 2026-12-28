package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.FactoryWorld;
import com.gtnhrts.navigation.MovementStrategy;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OilfieldNavigationTest {
    private static final int X = 76 * 16 + 8, Z = -3 * 16 + 8;
    private static final Goals.GroundNear FIELD = new Goals.GroundNear(X, Z, 2);

    private static class Surface extends FactoryWorld {
        Surface() { super(68, false); }
        @Override protected boolean solid(int x, int y, int z) { return y < 68; }
        @Override public boolean isLoaded(int x, int z) { return Math.abs(x-X) <= 16 && Math.abs(z-Z) <= 24; }
    }

    @Test void walkingReachesTheActualFloorWithoutChangingThreeDimensionalGoals() {
        var world = new Surface();
        var start = new BlockPos3(X + 11, 68, Z + 22);
        var path = new AStarPathFinder(start, FIELD, world).calculate(500, 1000, Map.of(), true).orElseThrow();
        assertTrue(path.reachedGoal);
        assertEquals(68, path.dest().y);
        assertTrue(FIELD.canStopAt(world, path.dest()));
        assertTrue(FIELD.canStopAt(world, X+2, 68, Z));
        assertFalse(FIELD.canStopAt(world, X+2, 68, Z+1));
        assertFalse(Goals.near(X, 65, Z, 2).canStopAt(world, X, 68, Z));
    }

    @Test void flyingOverTheCenterStillRequiresDescentToDryGround() {
        var world = new Surface();
        var above = new BlockPos3(X, 108, Z);
        assertTrue(FIELD.requiresGround());
        assertFalse(FIELD.canStopAt(world, above));
        assertFalse(FIELD.canStopAt(world, X, 69, Z));
        var flight = new FlightPlan(world, above, MovementStrategy.FLIGHT, true, true, List.of(), null);
        var path = new AStarPathFinder(above, FIELD, world, null, flight)
                .calculate(500, 1000, Map.of(), true).orElseThrow();
        assertEquals(new BlockPos3(X, 68, Z), path.dest());
        // 贴地悬停与真正落地在同一格，只有接触地面后才结束导航。
        assertFalse(FIELD.canFinishAt(world, path.dest(), false));
        assertTrue(FIELD.canFinishAt(world, path.dest(), true));
        assertEquals(40, path.moves.size());
        assertTrue(path.moves.stream().allMatch(move -> move == MoveType.FLIGHT_DOWN));
    }

    @Test void aBadCenterUsesNearbyGroundAndChangedTerrainInvalidatesTheStop() {
        var unsafe = new Surface() {
            @Override public boolean isWater(int x, int y, int z) { return y == 68 && x == X && z == Z; }
            @Override public boolean isDangerous(int x, int y, int z) { return y == 67 && x == X+1 && z == Z; }
            @Override public boolean isDoorOrGate(int x, int y, int z) { return y == 69 && x == X && z == Z+1; }
            @Override public boolean isFarmland(int x, int y, int z) { return y == 67 && x == X-1 && z == Z; }
            @Override protected boolean solid(int x, int y, int z) {
                return super.solid(x,y,z) || y == 69 && x == X && z == Z-1;
            }
        };
        assertTrue(FIELD.canStopAt(new Surface(), X, 68, Z));
        for (int[] offset : new int[][]{{0,0},{1,0},{0,1},{-1,0},{0,-1}})
            assertFalse(FIELD.canStopAt(unsafe, X+offset[0], 68, Z+offset[1]));
        var start = new BlockPos3(X, 79, Z);
        var flight = new FlightPlan(unsafe, start, MovementStrategy.SMART, true, true, List.of(), null);
        var path = new AStarPathFinder(start, FIELD, unsafe, null, flight)
                .calculate(500, 1000, Map.of(), true).orElseThrow();
        assertTrue(FIELD.canStopAt(unsafe, path.dest()));
        assertNotEquals(new BlockPos3(X, 68, Z), path.dest());
    }

    @Test void unknownOrFloodedGroundCannotBeReportedAsArrival() {
        var water = new Surface() {
            @Override public boolean isWater(int x, int y, int z) { return y == 68; }
        };
        assertFalse(FIELD.canStopAt(water, X, 68, Z));
        assertFalse(FIELD.canFinishAt(water, new BlockPos3(X, 68, Z), true));
        assertFalse(FIELD.canStopAt(new Surface() {
            @Override public boolean isFlightHazard(int x, int y, int z) { return y == 67; }
        }, X, 68, Z));
        assertFalse(FIELD.canStopAt(null, X, 68, Z));
        assertFalse(FIELD.canStopAt(new Surface() {
            @Override public boolean isLoaded(int x, int z) { return false; }
        }, X, 68, Z));
    }
}
