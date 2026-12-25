package com.gtnhrts.navigation.pathing;

import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.navigation.pathing.MoveType.*;
import static org.junit.jupiter.api.Assertions.*;

class FlightPathTest {
    private static final FlightPath.Clearance OPEN = (x, y, z) -> true;

    private static PathResult path(MoveType... moves) {
        var positions = new ArrayList<BlockPos3>();
        var p = new BlockPos3(0, 70, 0);
        positions.add(p);
        for (var move : moves) {
            p = p.offset(move.dx, move.dy, move.dz);
            positions.add(p);
        }
        return new PathResult(positions, Arrays.asList(moves), Goals.block(p), true, 0, 0);
    }

    @Test void doesNotCutAcrossACornerShaftDoorOrNewObstacle() {
        var turn = path(TRAVERSE_EAST, TRAVERSE_EAST, TRAVERSE_EAST, TRAVERSE_NORTH);
        assertEquals(3, FlightPath.target(turn, 0, .8, OPEN));
        assertEquals(2, FlightPath.target(turn, 0, .8, (x, y, z) -> x != 3));
        assertEquals(2, FlightPath.progress(turn, 0, 3, 3.5, 70, .5, .65, 0));
        assertEquals(2, FlightPath.progress(turn, 0, 3, 3.5, 70, .5, .06, 0));
        assertEquals(2, FlightPath.progress(turn, 0, 3, 3.65, 70, .5, .02, 0));
        assertEquals(3, FlightPath.progress(turn, 0, 3, 3.65, 70, .5, -.02, 0));
        var shaft = path(TRAVERSE_EAST, TRAVERSE_EAST, FLIGHT_DOWN, FLIGHT_DOWN, FLIGHT_DOWN, TRAVERSE_WEST);
        assertEquals(2, FlightPath.target(shaft, 0, .8, OPEN));
        assertEquals(5, FlightPath.target(shaft, 2, 0, OPEN));
        assertEquals(4, FlightPath.progress(shaft, 2, 5, 2.5, 68, .5, 0, 0));
        assertEquals(2, FlightPath.progress(shaft, 2, 5, 2.9, 68, .5, 0, 0));
        var diagonal = path(DIAGONAL_SE, DIAGONAL_SE, DIAGONAL_SE, DIAGONAL_SE);
        assertEquals(2, FlightPath.target(diagonal, 0, .7, (x, y, z) -> x != 3 || z != 2));
    }

    @Test void alternatingCardinalAndDiagonalStepsKeepCruisingInOpenAir() {
        var steps = new MoveType[40];
        for (int i = 0; i < steps.length; i++) steps[i] = i % 2 == 0 ? TRAVERSE_EAST : DIAGONAL_SE;
        var route = path(steps);
        assertEquals(5, FlightPath.progress(route, 1, 21, 5.3, 70, 2.9, 2, 1));
        for (int i = 0; i < 30; i++) {
            int end = FlightPath.target(route, i, .7, OPEN);
            assertTrue(end >= i + 8);
            BlockPos3 a = route.positions.get(i), b = route.positions.get(end);
            assertTrue(FlightMotion.horizontal(b.x - a.x, b.z - a.z, .6, .3, .05, true).sprint());
        }
    }

    @Test void narrowAislesAndStationsLimitTheApproachBeforeTheLastBlock() {
        var moves = new MoveType[20];
        Arrays.fill(moves, TRAVERSE_EAST);
        var route = path(moves);
        FlightPath.Clearance machines = (x, y, z) -> x < 6 || z == 0;
        assertEquals(6, FlightPath.target(route, 0, .9, machines));
        assertEquals(8, FlightPath.target(route, 6, .4, machines));
        assertFalse(FlightMotion.horizontal(2, 0, .4, 0, .05, true).sprint());
        assertFalse(FlightMotion.horizontal(6, 0, .9, 0, .02, true).sprint());
        assertEquals(4, FlightPath.progress(route, 1, 15, 4.6, 70, .5, 2.2, 0));
        assertEquals(1, FlightPath.progress(route, 1, 15, 4.6, 68, .5, 2.2, 0));
    }

    @Test void sustainedInputReachesGameSpeedThenStopsInsideOneBlockEvenWithBoost() {
        simulate(.05, 0, false);
        simulate(.14, 0, false);
        simulate(.02, .10, false);
        simulate(.16, 0, true);
        simulate(.02, .18, true);
    }

    // 1.7.10 每刻先按输入加速、移动，再乘空气阻力。背包只给前进加速，不能倒着喷射。
    private static void simulate(double acceleration, double boost, boolean diagonal) {
        var moves = new MoveType[80];
        for (int i = 0; i < moves.length; i++) moves[i] = diagonal && i % 2 != 0 ? DIAGONAL_SE : TRAVERSE_EAST;
        var route = path(moves);
        double x = .5, z = .5, vx = 0, vz = 0, peak = 0;
        int index = 0;
        for (int tick = 0; tick < 200; tick++) {
            // 进入目标格后引擎还要停稳，才可以开箱或向下降落。
            double speed = Math.hypot(vx, vz);
            boolean inGoal = route.goal.isInGoal((int) x, 70, (int) z);
            int end = inGoal ? moves.length : FlightPath.target(route, index, speed, OPEN);
            if (!inGoal) index = FlightPath.progress(route, index, end, x, 70, z, vx, vz);
            var target = route.positions.get(end);
            double dx = target.x + .5 - x, dz = target.z + .5 - z;
            var motion = FlightMotion.horizontal(dx, dz, vx, vz, acceleration, !inGoal);
            if (x < 55) {
                assertTrue(motion.sprint());
                assertEquals(1f, motion.forward());
            }
            if (inGoal && FlightMotion.centered(dx, dz, vx, vz)) {
                assertTrue(peak >= .95 * (.98 * acceleration + boost) * .91 / .09);
                assertTrue(Math.hypot(dx - vx / .09, dz - vz / .09) <= .32);
                return;
            }
            double yaw = Math.toRadians(motion.yaw());
            double thrust = motion.forward() * .98 * acceleration + (motion.sprint() ? boost : 0);
            vx -= Math.sin(yaw) * thrust;
            vz += Math.cos(yaw) * thrust;
            x += vx;
            z += vz;
            vx *= .91;
            vz *= .91;
            peak = Math.max(peak, Math.hypot(vx, vz));
            assertTrue(x <= 80.6 && vx >= 0 && x - index < 4.5, "过冲、掉头或偏离航段 @" + x);
        }
        fail("未能停稳 @" + x);
    }
}
