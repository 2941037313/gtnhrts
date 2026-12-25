package com.gtnhrts.navigation;

import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.ActionCosts;
import com.gtnhrts.navigation.pathing.MoveType;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.world.BlockPos3;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AirRouteTest {
    private static final BlockPos3 START = new BlockPos3(0, 68, 0);
    private static final BlockPos3 SKY = new BlockPos3(6, 71, 0);

    private static FactoryWorld air(boolean enabled) {
        return new FactoryWorld(111, false) {
            @Override protected boolean solid(int x, int y, int z) { return y <= 63; }
            @Override public boolean canFlyOrJetpack() { return enabled; }
            @Override public int maxFallHeight() { return enabled ? 40 : 3; }
        };
    }

    private static Optional<PathResult> route(BlockPos3 start, BlockPos3 dest, boolean fly) {
        return new AStarPathFinder(start, Goals.block(dest), air(fly)).calculate(500, 1000, Map.of(), true);
    }

    @Test void levelJetpackWithoutHoverFlagCanReachTheReportedAirTargetAndComeBack() {
        var tracker = new FlightStateTracker();
        for (int tick = 0; tick < 3; tick++) {
            assertFalse(tracker.sample(tick, false, false, true, false, false, false, 0));
            assertFalse(tracker.sample(tick, false, false, true, false, false, false, 0));
            assertTrue(tracker.pending());
        }
        boolean flying = tracker.sample(3, false, false, true, false, false, false, 0);
        assertTrue(flying);
        assertFalse(tracker.pending());
        var up = route(START, SKY, flying).orElseThrow();
        assertEquals(SKY, up.dest());
        assertTrue(up.moves.contains(MoveType.FLIGHT_UP));
        var down = route(SKY, START, flying).orElseThrow();
        assertEquals(START, down.dest());
        assertTrue(down.moves.contains(MoveType.FLIGHT_DOWN));
        assertFalse(tracker.sample(4, false, false, false, false, false, false, 0));
    }

    @Test void freeFallJumpApexAndAbsentEquipmentNeverEnableAnAirRoute() {
        var tracker = new FlightStateTracker();
        int tick = 0;
        for (double dy : new double[]{0.42, 0.33, 0.25, 0.16, 0.08, 0, -0.08, -0.16, -0.24}) {
            assertFalse(tracker.sample(tick++, false, false, true, false, false, false, dy));
        }
        for (int i = 0; i < 20; i++) {
            assertFalse(tracker.sample(tick++, false, false, true, false, false, false, -0.45));
        }
        for (int i = 0; i < 20; i++) {
            assertFalse(tracker.sample(tick++, false, false, false, false, false, false, 0));
        }
        assertTrue(route(START, SKY, false).isEmpty());
    }

    @Test void aGroundedOrSyntheticJumpCannotBeItsOwnFlightProof() {
        var tracker = new FlightStateTracker();
        assertFalse(tracker.sample(0, true, false, true, false, false, true, 0));
        for (int i = 1; i < 10; i++)
            assertFalse(tracker.sample(i, false, false, true, false, false, false, 0));
        assertFalse(tracker.sample(10, true, false, true, false, false, false, 0));
        assertFalse(tracker.sample(11, false, false, true, false, false, false, 0));
        assertFalse(tracker.sample(14, false, false, true, false, false, false, 0));
        assertFalse(tracker.sample(15, false, false, true, false, false, false, 0));
        assertFalse(tracker.sample(16, false, false, true, false, false, false, 0));
    }

    @Test void airborneLandingUsesControlledDescentInsteadOfGroundDropOrStairs() {
        var floor = new BlockPos3(5, 64, 0);
        var path = route(SKY, floor, true).orElseThrow();
        assertEquals(floor, path.dest());
        assertEquals(7, path.moves.stream().filter(m -> m == MoveType.FLIGHT_DOWN).count());
        assertTrue(path.moves.stream().noneMatch(m -> m.dy < 0 && m != MoveType.FLIGHT_DOWN));
        var result = new MoveType.MoveResult();
        MoveType.DESCEND_EAST.evaluate(air(true), 0, 65, 0, result);
        assertEquals(ActionCosts.COST_INF, result.cost);
        MoveType.DESCEND_EAST.evaluate(air(false), 0, 65, 0, result);
        assertTrue(result.cost < ActionCosts.COST_INF);
    }

    @Test void walkingOnlyAreaCannotBeEnteredByFlyingAcrossAir() {
        var world = air(true);
        var dest = START.offset(3, 0, 0);
        var restricted = new AStarPathFinder(START, Goals.block(dest), world,
                (x, y, z) -> x == dest.x && y == dest.y && z == dest.z);
        assertTrue(restricted.calculate(500, 1000, Map.of(), true).isEmpty());
        assertTrue(route(START, dest, true).isPresent());
    }

    @Test void correctingHeightCannotDoubleTapOutOfNativeFlight() {
        var jump = new TakeoffInput.InFlightJump();
        assertTrue(jump.apply(1, true));
        assertTrue(jump.apply(2, true));
        assertFalse(jump.apply(3, false));
        for (int tick = 4; tick < 9; tick++) assertFalse(jump.apply(tick, true));
        for (int tick = 9; tick <= 20; tick++) assertTrue(jump.apply(tick, true));
        assertFalse(jump.apply(21, false));
        assertTrue(jump.apply(22, true));
    }

    @Test void repeatedFlightModeChangesWithoutProgressHaveABound() {
        var recovery = new PathRecovery();
        for (int i = 0; i < 6; i++) assertFalse(recovery.repeatedSearch(START.offset(i % 2, 0, 0)));
        assertTrue(recovery.repeatedSearch(START));
        assertFalse(recovery.repeatedSearch(SKY));
        recovery.clear();
        assertFalse(recovery.repeatedSearch(START));
    }
}
