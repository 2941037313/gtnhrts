package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.FactoryWorld;
import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.MovementStrategy;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.FlightPlan;
import com.gtnhrts.navigation.pathing.PathExecutor;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BlastFurnaceStandTest {
    private static final BlockPos3 BUS = new BlockPos3(14, 68, 73);
    private static final BlockPos3 OUTPUT = new BlockPos3(16, 68, 73);
    private static final List<BlockPos3> PORTS = List.of(OUTPUT, new BlockPos3(12, 68, 73),
            new BlockPos3(15, 68, 71), new BlockPos3(15, 68, 75),
            new BlockPos3(13, 68, 71), new BlockPos3(13, 68, 75),
            BUS, new BlockPos3(15, 68, 73), new BlockPos3(13, 68, 73));
    private static final BlockPos3 SIDE = new BlockPos3(18, 65, 70);
    private static final BlockPos3 EDGE = new BlockPos3(15, 69, 71);
    private static final BlockPos3 TOP = BUS.up();
    private static final List<BlockPos3> STANDS = List.of(SIDE, EDGE, TOP, TOP.up());

    private static class Furnaces extends FactoryWorld {
        Furnaces() { super(65, false); }
        @Override public boolean isLoaded(int x, int z) { return x >= 5 && x <= 30 && z >= 40 && z <= 80; }
        @Override protected boolean solid(int x, int y, int z) {
            return y < 65 || x >= 12 && x <= 16 && z >= 71 && z <= 75 && y <= 68;
        }
    }

    @Test void sameSpotReachesBothOutputsAllFourControllersAndAllInputs() {
        for (var port : PORTS) {
            var shared = BlastFurnaceStand.shared(port, STANDS, PORTS, List.of(BUS),
                    s -> p -> p.distSq(s.x + .5, s.y + 1.84, s.z + .5) <= 4.05 * 4.05);
            assertEquals(TOP, shared.get(0));
        }
        assertEquals(List.of(TOP.up()), BlastFurnaceStand.shared(OUTPUT, STANDS, PORTS, List.of(BUS),
                s -> p -> s.equals(TOP.up()) || !p.equals(BUS)));
        assertTrue(BlastFurnaceStand.shared(OUTPUT, STANDS, PORTS, List.of(BUS), s -> p -> p.equals(OUTPUT)).isEmpty());
    }

    @Test void takeOffAndPassTheFirstVisibleEdgeOnTheWayToTheSharedRoof() {
        var world = new Furnaces();
        var goal = new Goals.VisibleStand(OUTPUT, Set.copyOf(STANDS), false, null, List.of(TOP, EDGE));
        for (var start : List.of(new BlockPos3(26, 65, 43), new BlockPos3(11, 65, 76))) {
            var plan = new FlightPlan(world, start, MovementStrategy.FLIGHT, false, true, List.of(), null);
            var route = new AStarPathFinder(start, goal, world, null, plan).calculate(500, 1000).orElseThrow();
            assertEquals(PathResult.Transition.TAKE_OFF, route.transition);
            var air = new PathExecutor(route, false, false, false, world).afterTakeoff(start.up());
            assertNotNull(air);
            assertEquals(TOP, air.getPath().dest());
            assertFalse(air.hasReachedGoal(EDGE));
            assertTrue(air.hasReachedGoal(TOP));
        }
    }

    @Test void aQuickTouchdownDoesNotQueueAnotherTakeoffAtTheSameSpot() {
        var world = new Furnaces();
        var start = new BlockPos3(11, 65, 76);
        var goal = new Goals.VisibleStand(BUS, Set.of(TOP), false, null, List.of(TOP));
        var plan = new FlightPlan(world, start, MovementStrategy.FLIGHT, FlightSafety.AGGRESSIVE,
                false, true, List.of(), null, start);
        var route = new AStarPathFinder(start, goal, world, null, plan).calculate(500, 1000).orElseThrow();
        assertEquals(PathResult.Transition.TAKE_OFF, route.transition);
        assertFalse(FlightPlan.nearLaunch(start, route.dest().x + .5, route.dest().z + .5));
        var air = new PathExecutor(route, false, false, false, world).afterTakeoff(route.dest().up());
        assertNotNull(air);
        assertEquals(TOP, air.getPath().dest());
    }

    @Test void onFootHeadForTheStairsBeforeVisitingEitherSide() {
        var world = new Furnaces() {
            @Override protected boolean solid(int x, int y, int z) {
                return super.solid(x, y, z) || x == 14 && z >= 67 && z <= 70 && y <= z - 2;
            }
            @Override public boolean isStair(int x, int y, int z) {
                return x == 14 && z >= 67 && z <= 70 && y == z - 2;
            }
        };
        var start = new BlockPos3(26, 65, 43);
        var stands = Set.of(SIDE, TOP, EDGE);
        var sideOnly = new Goals.VisibleStand(OUTPUT, stands, false);
        var old = new AStarPathFinder(start, sideOnly, world).calculate(500, 1000).orElseThrow();
        assertEquals(SIDE, old.dest());
        var preferred = new Goals.VisibleStand(OUTPUT, stands, false, null, List.of(TOP, EDGE));
        var route = new AStarPathFinder(start, preferred, world).calculate(500, 1000).orElseThrow();
        assertEquals(TOP, route.dest(), route.positions::toString);
        assertTrue(route.positions.contains(new BlockPos3(14, 69, 70)));
        assertFalse(route.positions.contains(SIDE));
        var otherSide = Set.of(new BlockPos3(11, 65, 75), TOP);
        var exit = new Goals.WalkExit(BUS, otherSide);
        var controller = new Goals.VisibleStand(PORTS.get(5), otherSide, false, exit, List.of(TOP));
        var across = new AStarPathFinder(new BlockPos3(11, 65, 76), controller, world)
                .calculate(500, 1000).orElseThrow();
        assertEquals(TOP, across.dest(), across.positions::toString);
    }

    @Test void stairsThatEndLevelWithThePortsStillReachTheInputEvenIfTheRoofIsDisconnected() {
        var world = new Furnaces() {
            @Override protected boolean solid(int x, int y, int z) {
                return super.solid(x, y, z) || x == 14 && z >= 67 && z <= 69 && y <= z - 2;
            }
        };
        var platform = new BlockPos3(14, 68, 69);
        var controller = PORTS.get(2);
        var stands = List.of(new BlockPos3(17, 65, 69), TOP, platform);
        var shared = BlastFurnaceStand.shared(controller, stands, PORTS, List.of(BUS),
                s -> p -> s.equals(TOP) || p.equals(controller) || p.equals(BUS));
        assertEquals(List.of(TOP, platform), shared);
        var goal = new Goals.VisibleStand(controller, Set.copyOf(stands), false, null, shared);
        var route = new AStarPathFinder(new BlockPos3(19, 65, 69), goal, world).calculate(500, 1000).orElseThrow();
        assertEquals(platform, route.dest(), route.positions::toString);
    }

    @Test void aBlockedRoofOrGroundOnlyRouteStillUsesTheSide() {
        var world = new Furnaces() {
            @Override protected boolean solid(int x, int y, int z) {
                return y == 68 || super.solid(x, y, z);
            }
        };
        var start = new BlockPos3(21, 65, 70);
        var goal = new Goals.VisibleStand(OUTPUT, Set.of(SIDE, TOP), false, null, List.of(TOP));
        for (boolean allow : List.of(true, false)) {
            var plan = allow ? new FlightPlan(world, start, MovementStrategy.FLIGHT, false, true, List.of(), null) : null;
            var route = new AStarPathFinder(start, goal, world, null, plan).calculate(500, 1000).orElseThrow();
            assertEquals(SIDE, route.dest());
            assertTrue(route.reachedGoal);
        }
    }
}
