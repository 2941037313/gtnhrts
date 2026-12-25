package com.gtnhrts.rts.test.autocore.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavCodes;
import com.gtnhrts.rts.autocore.nav.NavPlanner;
import com.gtnhrts.rts.autocore.nav.NavReach;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class NavReachTest {
    private static final Clock ZERO = new Clock() {
        @Override public long epochMillis() { return 0L; }
        @Override public long monotonicNanos() { return 0L; }
    };

    private static final class Terrain {
        final Map<BlockPos, NavBlock> blocks = new LinkedHashMap<>();
        Terrain air(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), block(x, y, z, false, List.of(), false));
            return this;
        }
        Terrain solid(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), block(x, y, z, true,
                    List.of(new NavAabb(0, 0, 0, 1, 1, 1)), true));
            return this;
        }
        Terrain glass(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), block(x, y, z, true, List.of(), true));
            return this;
        }
        Terrain unloaded(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), false, List.of(),
                    false, false, false, false, false, false, "test:unloaded"));
            return this;
        }
        private static NavBlock block(int x, int y, int z, boolean sight, List<NavAabb> boxes, boolean dummy) {
            return new NavBlock(new BlockPos(x, y, z), true, boxes, false, false, false, false, false, sight, "test:block");
        }
        NavWorld world() { return new NavWorld(7L, 0, new ArrayList<>(blocks.values())); }
    }

    private static Terrain corridor() {
        Terrain t = new Terrain();
        for (int x = 0; x <= 2; x++) {
            t.solid(x, 63, 0);
            for (int y = 64; y <= 67; y++) t.air(x, y, 0);
        }
        t.solid(3, 64, 0);
        return t;
    }

    private static MovementPolicy policy(boolean los) {
        return new MovementPolicy(EnumSet.allOf(MoveKind.class), 20000, 250L, 3, 40, 1.5, los);
    }

    private static InteractionTarget target(int x, int y, int z, long reach) {
        return new InteractionTarget(new WorldPos(0, new BlockPos(x, y, z)), BlockFace.WEST, "test:machine", Set.of(), reach);
    }

    private static Path plan(Terrain t, InteractionTarget target, MovementPolicy policy) {
        WorldPos start = new WorldPos(0, new BlockPos(0, 64, 0));
        Observation obs = new Observation(5L, 7L, "test", Confidence.OBSERVED);
        WorldSnapshot snap = new WorldSnapshot(7L, 0, 5L, obs,
                new PlayerView(start, start, BlockFace.NORTH, true, false, 0L), List.of(), List.of());
        return new NavPlanner(ZERO).plan(t.world(), new NavigationRequest("reach", 1L, snap, start, target, policy));
    }

    @Test
    void candidatesFaceTargetFaceCenterAreFiniteReachSortedAndOutsideTargetCube() {
        Terrain t = corridor();
        NavWorld world = t.world();
        List<StandingSpot> spots = NavReach.candidates(world, target(3, 64, 0, 4500L), policy(true));
        assertEquals(3, spots.size());
        StandingSpot nearest = spots.get(0);
        assertEquals(new BlockPos(2, 64, 0), nearest.feet().pos());
        assertEquals(0, nearest.feet().dimension());
        assertEquals(BlockFace.EAST, nearest.facing(), "standing west of target faces east toward it");
        assertEquals(3.0d, nearest.aimX(), 0.00001d);
        assertEquals(64.5d, nearest.aimY(), 0.00001d);
        assertEquals(0.5d, nearest.aimZ(), 0.00001d);
        double expected = Math.sqrt(0.5 * 0.5 + (64.5 - (64.0 + 1.62)) * (64.5 - (64.0 + 1.62)));
        assertEquals(expected, nearest.eyeReach(), 0.00001d);
        assertEquals(0.0d, nearest.cost());
        for (int i = 1; i < spots.size(); i++) {
            assertTrue(spots.get(i - 1).eyeReach() <= spots.get(i).eyeReach());
        }
        assertTrue(spots.stream().noneMatch(s -> s.feet().pos().equals(new BlockPos(3, 64, 0))),
                "never selects a position inside the target collision cube");
        assertTrue(NavReach.reachable(world, target(3, 64, 0, 4500L), policy(true)));
        assertEquals(spots, NavReach.candidates(world, target(3, 64, 0, 4500L), policy(true)));
    }

    @Test
    void safePositionsButOutOfReachAreTargetBlocked003() {
        NavWorld world = corridor().world();
        NavReach.Assessment assessment = NavReach.assess(world, target(3, 64, 0, 1000L), policy(true));
        assertTrue(assessment.targetLoaded());
        assertTrue(assessment.safePositions());
        assertTrue(assessment.candidates().isEmpty());
        assertFalse(NavReach.reachable(world, target(3, 64, 0, 1000L), policy(true)));
        Path path = plan(corridor(), target(3, 64, 0, 1000L), policy(true));
        assertEquals(NavigationStatus.FAILED, path.status());
        assertEquals(NavCodes.TARGET_BLOCKED, path.diagnosticCode());
        assertTrue(path.nodes().isEmpty());
    }

    @Test
    void sightBlockingGlassRejectsCandidatesOnlyWhenPolicyRequiresLineOfSight() {
        Terrain t = corridor().glass(1, 65, 0).glass(2, 65, 0);
        NavWorld world = t.world();
        NavReach.Assessment blocked = NavReach.assess(world, target(3, 64, 0, 4500L), policy(true));
        assertTrue(blocked.safePositions(), "safe stand cells still exist behind the obstruction");
        assertTrue(blocked.candidates().isEmpty(), () -> blocked.candidates().toString());
        Path path = plan(t, target(3, 64, 0, 4500L), policy(true));
        assertEquals(NavCodes.TARGET_BLOCKED, path.diagnosticCode());
        NavReach.Assessment optional = NavReach.assess(world, target(3, 64, 0, 4500L), policy(false));
        assertFalse(optional.candidates().isEmpty(), "policy may explicitly waive line of sight");
        assertEquals(new BlockPos(2, 64, 0), optional.candidates().get(0).spot().feet().pos());
    }

    @Test
    void noSafePositionNextToIsolatedTargetReturns002WhileStartItselfRemainsValid() {
        Terrain t = new Terrain();
        t.solid(0, 63, 0).air(0, 64, 0).air(0, 66, 0);
        // A passable target occupies the player's own body cell: no position outside its cube exists.
        t.blocks.put(new BlockPos(0, 65, 0), Terrain.block(0, 65, 0, false, List.of(), false));
        NavReach.Assessment assessment = NavReach.assess(t.world(), target(0, 65, 0, 4500L), policy(false));
        assertTrue(assessment.targetLoaded());
        assertFalse(assessment.safePositions());
        assertTrue(assessment.candidates().isEmpty());
        Path path = plan(t, target(0, 65, 0, 4500L), policy(false));
        assertEquals(NavigationStatus.FAILED, path.status());
        assertEquals(NavCodes.NO_STANDING, path.diagnosticCode());
        assertTrue(path.nodes().isEmpty());
        assertTrue(path.standingSpot() == null);
    }

    @Test
    void unloadedTargetCannotSupplyStandingEvidenceAndNeverGuessesLoaded() {
        Terrain t = corridor();
        t.unloaded(3, 64, 0);
        NavReach.Assessment assessment = NavReach.assess(t.world(), target(3, 64, 0, 4500L), policy(false));
        assertFalse(assessment.targetLoaded());
        assertFalse(assessment.safePositions());
        assertTrue(assessment.candidates().isEmpty());
        Path path = plan(t, target(3, 64, 0, 4500L), policy(false));
        assertEquals(NavigationStatus.FAILED, path.status());
        assertEquals(NavCodes.NO_STANDING, path.diagnosticCode(), "public class 002, internal loaded evidence NAV-002");
        assertTrue(path.nodes().isEmpty());
    }
}
