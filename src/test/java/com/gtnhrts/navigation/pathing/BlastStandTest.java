package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.FactoryWorld;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BlastStandTest {
    private static final BlockPos3 OUTLET = new BlockPos3(3542, 105, 667);
    private static final BlockPos3 CONTROL = new BlockPos3(3542, 102, 666);
    private static final BlockPos3 INPUT = new BlockPos3(3541, 102, 667);
    private static final BlockPos3 START = new BlockPos3(3546, 104, 669);
    private static final BlockPos3 LEDGE = new BlockPos3(3543, 104, 668);
    private static final BlockPos3 AISLE = new BlockPos3(3544, 102, 666);
    private static final BlockPos3 FEED = new BlockPos3(3543, 102, 666);

    // 模拟地形。近路能从 106 落上 104 的台子，但爬不回去，向外落到 100 又超过三格。
    // 反向绕楼梯可到 102 的过道，两个位置都能点到控制器。
    private static class Workshop extends FactoryWorld {
        Workshop() { super(106, false); }

        @Override public boolean isLoaded(int x, int z) {
            return x >= 3540 && x <= 3550 && z >= 665 && z <= 670;
        }

        @Override protected boolean solid(int x, int y, int z) {
            if (y == 99) return true;
            if (z == 669 && x >= 3545 && x <= 3549)
                return y == (x == 3545 ? 104 : x <= 3547 ? 103 : 103 - (x - 3547));
            if (z == 668 && x >= 3543 && x <= 3545) return y == (x == 3543 ? 103 : 105);
            return y == 101 && (z == 666 && x >= 3543 && x <= 3549 || x == 3549 && z >= 667 && z <= 668);
        }
    }

    private static PathResult route(IWorldView world, BlockPos3 from, Goals.VisibleStand goal) {
        return new AStarPathFinder(from, goal, world).calculate(500, 1000, Map.of(), true).orElseThrow();
    }

    private static Goals.VisibleStand check(BlockPos3 target, Set<BlockPos3> options, BlockPos3 next) {
        return new Goals.VisibleStand(target, options, false, new Goals.WalkExit(next, options));
    }

    @ParameterizedTest
    @ValueSource(ints = {666, 668})
    void checkControllerThenReachBusWithoutBreakingPlacingOrDroppingFourBlocks(int z) {
        var world = new Workshop();
        var control = new BlockPos3(CONTROL.x, CONTROL.y, z);
        var bus = z == 666 ? INPUT : INPUT.offset(-1, 0, 0);
        var feed = new Goals.VisibleStand(bus, Set.of(FEED), false);
        assertTrue(new AStarPathFinder(LEDGE, feed, world).calculate(500, 1000, Map.of(), true).isEmpty());
        var options = Set.of(LEDGE, AISLE);
        assertEquals(LEDGE, route(world, START, new Goals.VisibleStand(control, options, false)).dest());
        var visit = route(world, START, check(control, options, bus));
        assertEquals(AISLE, visit.dest(), visit.positions::toString);
        assertEquals(FEED, route(world, visit.dest(), feed).dest());
    }

    @Test void sameOutletAndControllerCanUseTheHigherLandingWhenStairsLeadToTheBus() {
        var world = new Workshop() {
            @Override protected boolean solid(int x, int y, int z) {
                return isStair(x, y, z) || super.solid(x, y, z);
            }
            @Override public boolean isStair(int x, int y, int z) {
                return x == 3543 && y == 102 && z == 667;
            }
        };
        var options = Set.of(LEDGE, AISLE);
        var outlet = check(OUTLET, options, CONTROL);
        assertEquals(AISLE, route(new Workshop(), START, outlet).dest());
        assertEquals(LEDGE, route(world, START, outlet).dest());
        var controller = check(CONTROL, options, INPUT);
        assertEquals(LEDGE, route(world, START, controller).dest());
        assertTrue(route(world, LEDGE, controller).moves.isEmpty());
        var unstable = new Goals.VisibleStand(CONTROL, options, false, new Goals.WalkExit(INPUT, Set.of(AISLE)));
        assertEquals(AISLE, route(world, START, unstable).dest());
        var down = route(world, LEDGE, new Goals.VisibleStand(INPUT, Set.of(FEED), false));
        assertEquals(2, down.moves.size());
        assertEquals(FEED, down.dest());
        // 这段下行已记为受阻时，不能把它当成仍可用的出口。
        var stair = down.positions.get(1);
        var blocked = Map.of(AStarPathFinder.packNodeKey(LEDGE.x, LEDGE.y, LEDGE.z),
                Map.of(AStarPathFinder.packNodeKey(stair.x, stair.y, stair.z), Double.POSITIVE_INFINITY));
        var detour = new AStarPathFinder(START, controller, world).calculate(500, 1000, blocked).orElseThrow();
        assertEquals(AISLE, detour.dest());
    }

    @Test void unreachableLowerPositionsNeverDiscardTheOnlyReachableUpperLanding() {
        var world = new Workshop() {
            @Override protected boolean solid(int x, int y, int z) {
                return y == 99 || y >= 103 && super.solid(x, y, z);
            }
        };
        var stands = new LinkedHashSet<BlockPos3>();
        for (int i = 0; i < 8; i++) stands.add(new BlockPos3(3540 + i % 4, 100, 665 + i / 4));
        var exit = new Goals.WalkExit(INPUT, stands);
        stands.add(LEDGE);
        var path = route(world, START, new Goals.VisibleStand(CONTROL, stands, false, exit));
        assertTrue(path.reachedGoal);
        assertEquals(LEDGE, path.dest());
        assertTrue(new PathExecutor(path, false, false, false, world).hasReachedGoal(LEDGE));
    }

    @Test void crossingAVisibleRoofOnTheWayToTheLowerAisleDoesNotEndTheWalk() {
        var world = new FactoryWorld(89, false) {
            @Override protected boolean solid(int x, int y, int z) { return y == 85 || y == 88 && x <= 4; }
            @Override public boolean isPlainFloor(int x, int y, int z) { return isSafeGround(x, y, z); }
        };
        var start = new BlockPos3(0, 89, 0);
        var roof = new BlockPos3(2, 89, 0);
        var lower = new BlockPos3(5, 86, 0);
        var stand = check(new BlockPos3(3, 89, 1), Set.of(roof, lower), lower.up());
        var path = route(world, start, stand);
        assertTrue(path.positions.contains(roof));
        assertEquals(lower, path.dest());
        var executor = new PathExecutor(path, false, false, false, world);
        assertFalse(executor.hasReachedGoal(roof));
        assertTrue(executor.hasReachedGoal(lower));
    }

    @Test void doorwayIsNeverAFallbackAndAnUnreachableTargetStillHasNoPath() {
        var world = new Workshop() {
            @Override public boolean isDoorOrGate(int x, int y, int z) {
                return x == LEDGE.x && y == LEDGE.y && z == LEDGE.z;
            }
        };
        var goal = check(CONTROL, Set.of(LEDGE, AISLE), INPUT);
        assertEquals(AISLE, route(world, START, goal).dest());
        var blocked = check(CONTROL, Set.of(LEDGE, AISLE.down()), INPUT);
        assertTrue(new AStarPathFinder(START, blocked, world).calculate(500, 1000, Map.of(), true).isEmpty());
    }
}
