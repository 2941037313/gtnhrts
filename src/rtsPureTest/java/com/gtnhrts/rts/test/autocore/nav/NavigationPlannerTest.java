package com.gtnhrts.rts.test.autocore.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PathNode;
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
import com.gtnhrts.rts.autocore.nav.NavMoveGenerator;
import com.gtnhrts.rts.autocore.nav.NavPlanner;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class NavigationPlannerTest {
    private static final int REV = 7;
    private static final WorldPos START = new WorldPos(0, new BlockPos(0, 64, 0));
    private static final Clock FIXED = new Clock() {
        @Override public long epochMillis() { return 0L; }
        @Override public long monotonicNanos() { return 0L; }
    };

    private static final class Terrain {
        final Map<BlockPos, NavBlock> blocks = new LinkedHashMap<>();
        Terrain air(int x1, int x2, int y1, int y2, int z1, int z2) {
            for (int x = x1; x <= x2; x++) for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++)
                blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true, List.of(),
                        false, false, false, false, false, false, "test:air"));
            return this;
        }
        Terrain solid(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true,
                    List.of(new NavAabb(0, 0, 0, 1, 1, 1)), false, false, false, false, false, true, "test:stone"));
            return this;
        }
        Terrain boxes(int x, int y, int z, List<NavAabb> boxes) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true, boxes,
                    false, false, false, false, false, false, "test:shape"));
            return this;
        }
        Terrain slab(int x, int y, int z) {
            return boxes(x, y, z, List.of(new NavAabb(0, 0, 0, 1, 0.5, 1)));
        }
        Terrain door(int x, int y, int z, boolean openable, boolean boxes) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true,
                    boxes ? List.of(new NavAabb(0, 0, 0, 1, 1, 1)) : List.of(), true, openable,
                    false, false, false, false, "test:door"));
            return this;
        }
        Terrain ladder(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true, List.of(),
                    false, false, true, false, false, false, "test:ladder"));
            return this;
        }
        Terrain water(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true, List.of(),
                    false, false, false, true, false, false, "test:water"));
            return this;
        }
        Terrain lava(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true, List.of(),
                    false, false, false, false, true, false, "test:lava"));
            return this;
        }
        Terrain unloaded(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), false, List.of(),
                    false, false, false, false, false, false, "test:unloaded"));
            return this;
        }
        Terrain sightGlass(int x, int y, int z) {
            blocks.put(new BlockPos(x, y, z), new NavBlock(new BlockPos(x, y, z), true, List.of(),
                    false, false, false, false, false, true, "test:glass"));
            return this;
        }
        NavWorld world() { return world(REV, 0, false); }
        NavWorld world(int revision, int dimension, boolean reverse) {
            List<NavBlock> list = new ArrayList<>(blocks.values());
            if (reverse) Collections.reverse(list);
            return new NavWorld(revision, dimension, list);
        }
    }

    private static InteractionTarget target(int x, int y, int z, BlockFace face, long reachMm) {
        return new InteractionTarget(new WorldPos(0, new BlockPos(x, y, z)), face, "test:machine", Set.of(), reachMm);
    }

    private static MovementPolicy policy(Set<MoveKind> allowed, int nodes, long millis, boolean los) {
        return new MovementPolicy(allowed, nodes, millis, 3, 40, 1.5d, los);
    }

    private static MovementPolicy standard(int nodes, long millis) {
        return policy(MoveKindStandard.ALL, nodes, millis, true);
    }

    private static final class MoveKindStandard {
        static final Set<MoveKind> ALL = EnumSet.allOf(MoveKind.class);
    }

    private static NavigationRequest request(Terrain terrain, WorldPos start, int tx, int ty, int tz,
            BlockFace face, MovementPolicy policy, boolean canFly) {
        return request(terrain, REV, 0, start, tx, ty, tz, face, policy, canFly);
    }

    private static NavigationRequest request(Terrain terrain, int rev, int dim, WorldPos start,
            int tx, int ty, int tz, BlockFace face, MovementPolicy policy, boolean canFly) {
        Observation obs = new Observation(5L, rev, "test", Confidence.OBSERVED);
        PlayerView player = new PlayerView(start, start, BlockFace.NORTH, true, canFly, 0L);
        WorldSnapshot snapshot = new WorldSnapshot(rev, dim, 5L, obs, player, List.of(), List.of());
        return new NavigationRequest("req-1", 11L, snapshot, start, target(tx, ty, tz, face, 1400L), policy);
    }

    /** x0..2 floor supported corridor with a solid target block at x3,y64. */
    private static Terrain corridor() {
        Terrain t = new Terrain().air(0, 2, 64, 67, 0, 0);
        for (int x = 0; x <= 2; x++) t.solid(x, 63, 0);
        t.solid(3, 64, 0);
        return t;
    }

    @Test
    void slabUsesActualHalfHeightForWalkButReportsIntegerFeetCell() {
        Terrain t = corridor().slab(1, 64, 0);
        Path path = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, path.status(), path.diagnosticCode());
        assertEquals(List.of(MoveKind.WALK, MoveKind.WALK, MoveKind.WALK),
                path.nodes().stream().map(PathNode::move).toList());
        assertEquals(List.of(0.0d, 1.0d, 2.0d), path.nodes().stream().map(PathNode::cost).toList());
        assertEquals(new BlockPos(1, 64, 0), path.nodes().get(1).pos().pos(),
                "half-slab physical feet is +0.5 but C03 cell is the containing integer cell");
        assertEquals(new BlockPos(2, 64, 0), path.standingSpot().feet().pos());
        assertEquals(2.0d, path.standingSpot().cost());
        assertNull(path.diagnosticCode());
    }

    @Test
    void startingOnHalfSlabResolvesSameCellPhysicalHeightWithoutTeleport() {
        Terrain t = corridor().slab(0, 64, 0);
        Path path = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, path.status(), path.diagnosticCode());
        assertEquals(new BlockPos(0, 64, 0), path.nodes().get(0).pos().pos());
        assertEquals(List.of(MoveKind.WALK, MoveKind.WALK, MoveKind.WALK),
                path.nodes().stream().map(PathNode::move).toList());
        assertEquals(2.0d, path.standingSpot().cost());
    }

    @Test
    void fullBlockStepIsJumpOneWithTakeoffHeadClearanceAndBlocksWithoutClearance() {
        Terrain clear = new Terrain().air(0, 1, 64, 68, 0, 0);
        clear.solid(0, 63, 0).solid(1, 64, 0).solid(2, 65, 0);
        Path up = new NavPlanner(FIXED).plan(clear.world(), request(clear, START, 2, 65, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, up.status(), up.diagnosticCode());
        assertEquals(List.of(MoveKind.WALK, MoveKind.JUMP), up.nodes().stream().map(PathNode::move).toList());
        assertEquals(2, up.nodes().get(1).ticks());
        assertEquals(1.5d, up.standingSpot().cost());
        assertEquals(new BlockPos(1, 65, 0), up.standingSpot().feet().pos());
        Terrain blocked = new Terrain().air(0, 0, 64, 69, 0, 0).air(1, 1, 65, 69, 0, 0);
        blocked.solid(0, 63, 0).solid(1, 64, 0).solid(2, 65, 0).solid(0, 66, 0);
        Path no = new NavPlanner(FIXED).plan(blocked.world(), request(blocked, START, 2, 65, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.FAILED, no.status());
        assertEquals(NavCodes.NO_PATH, no.diagnosticCode());
        assertTrue(no.nodes().isEmpty());
    }

    @Test
    void stairCollisionBoxesDecideTopAndNeverBlockId() {
        Terrain t = new Terrain().air(0, 1, 64, 69, 0, 0).solid(0, 63, 0).solid(1, 63, 0);
        t.boxes(1, 64, 0, List.of(new NavAabb(0, 0, 0, 1, 0.5, 1), new NavAabb(0, 0.5, 0, 1, 1, 0.5)));
        NavMoveGenerator generator = new NavMoveGenerator(t.world(), standard(20000, 250L), false);
        List<NavMoveGenerator.Move> moves = generator.moves(new NavMoveGenerator.State(0, 0, 64.0d));
        NavMoveGenerator.Move onto = moves.stream().filter(m -> m.to().x() == 1).findFirst().orElseThrow();
        assertEquals(MoveKind.JUMP, onto.kind());
        assertEquals(65.0d, onto.to().feetY(), 0.0001d);
        // Same collision boxes under a different block ID produce the same move kind.
        t.blocks.put(new BlockPos(1, 64, 0), new NavBlock(new BlockPos(1, 64, 0), true,
                List.of(new NavAabb(0, 0, 0, 1, 0.5, 1), new NavAabb(0, 0.5, 0, 1, 1, 0.5)),
                false, false, false, false, false, false, "anything:custom"));
        assertEquals(MoveKind.JUMP, new NavMoveGenerator(t.world(), standard(20000, 250L), false)
                .moves(new NavMoveGenerator.State(0, 0, 64.0d)).stream().filter(m -> m.to().x() == 1)
                .findFirst().orElseThrow().kind());
    }

    @Test
    void twoHighWallWithoutGapIsNeverDugPlacedOrBridged() {
        Terrain t = corridor().solid(1, 64, 0).solid(1, 65, 0);
        Path path = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.FAILED, path.status());
        assertEquals(NavCodes.NO_PATH, path.diagnosticCode());
        assertNull(path.standingSpot());
        assertTrue(path.nodes().isEmpty());
        assertTrue(path.nodes().stream().noneMatch(n -> n.move() == MoveKind.FLY));
    }

    @Test
    void closedWoodenDoorNeedsDoorPolicyOpenDoorWalksAndIronOrLockedIsNeverOpened() {
        Terrain t = new Terrain().air(0, 2, 64, 67, 0, 0);
        for (int x = 0; x <= 2; x++) t.solid(x, 63, 0);
        t.door(1, 64, 0, true, true).door(1, 65, 0, true, true).solid(3, 64, 0);
        Path wooden = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, wooden.status(), wooden.diagnosticCode());
        assertEquals(List.of(MoveKind.WALK, MoveKind.DOOR, MoveKind.WALK),
                wooden.nodes().stream().map(PathNode::move).toList());
        assertEquals(2.0d, wooden.standingSpot().cost());
        Set<MoveKind> noDoor = EnumSet.allOf(MoveKind.class);
        noDoor.remove(MoveKind.DOOR);
        Path forbidden = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                policy(noDoor, 20000, 250L, true), false));
        assertEquals(NavCodes.NO_PATH, forbidden.diagnosticCode());
        Terrain alreadyOpen = new Terrain().air(0, 2, 64, 67, 0, 0);
        for (int x = 0; x <= 2; x++) alreadyOpen.solid(x, 63, 0);
        alreadyOpen.door(1, 64, 0, false, false).door(1, 65, 0, false, false).solid(3, 64, 0);
        Path open = new NavPlanner(FIXED).plan(alreadyOpen.world(), request(alreadyOpen, START, 3, 64, 0,
                BlockFace.WEST, standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, open.status());
        assertTrue(open.nodes().stream().noneMatch(n -> n.move() == MoveKind.DOOR), "open door is ordinary walk");
        Terrain iron = new Terrain().air(0, 2, 64, 67, 0, 0);
        for (int x = 0; x <= 2; x++) iron.solid(x, 63, 0);
        iron.door(1, 64, 0, false, true).door(1, 65, 0, false, true).solid(3, 64, 0);
        assertEquals(NavCodes.NO_PATH, new NavPlanner(FIXED).plan(iron.world(), request(iron, START, 3, 64, 0,
                BlockFace.WEST, standard(20000, 250L), false)).diagnosticCode());
    }

    @Test
    void ladderClimbsRealLadderCellsAndWaterSwimsOnlyWithSwimPolicy() {
        Terrain ladder = new Terrain().air(0, 1, 64, 69, 0, 0);
        ladder.solid(0, 63, 0).ladder(0, 65, 0).ladder(0, 66, 0).solid(1, 65, 0).air(1, 1, 66, 69, 0, 0)
                .solid(2, 66, 0);
        Path climbed = new NavPlanner(FIXED).plan(ladder.world(), request(ladder, START, 2, 66, 0,
                BlockFace.WEST, standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, climbed.status(), climbed.diagnosticCode());
        assertEquals(List.of(MoveKind.WALK, MoveKind.LADDER, MoveKind.JUMP),
                climbed.nodes().stream().map(PathNode::move).toList());
        assertEquals(2.5d, climbed.standingSpot().cost());
        assertEquals(new BlockPos(1, 66, 0), climbed.standingSpot().feet().pos());
        Set<MoveKind> noLadder = EnumSet.allOf(MoveKind.class);
        noLadder.remove(MoveKind.LADDER);
        assertEquals(NavCodes.NO_PATH, new NavPlanner(FIXED).plan(ladder.world(), request(ladder, START, 2, 66, 0,
                BlockFace.WEST, policy(noLadder, 20000, 250L, true), false)).diagnosticCode());
        Terrain water = corridor().water(1, 64, 0);
        Path swim = new NavPlanner(FIXED).plan(water.world(), request(water, START, 3, 64, 0, BlockFace.WEST,
                standard(20000, 250L), false));
        assertEquals(NavigationStatus.PLANNED, swim.status(), swim.diagnosticCode());
        assertEquals(List.of(MoveKind.WALK, MoveKind.SWIM, MoveKind.SWIM),
                swim.nodes().stream().map(PathNode::move).toList());
        assertEquals(4.0d, swim.standingSpot().cost());
        Set<MoveKind> noSwim = EnumSet.allOf(MoveKind.class);
        noSwim.remove(MoveKind.SWIM);
        assertEquals(NavCodes.NO_PATH, new NavPlanner(FIXED).plan(water.world(), request(water, START, 3, 64, 0,
                BlockFace.WEST, policy(noSwim, 20000, 250L, true), false)).diagnosticCode());
        Terrain lava = corridor().lava(1, 64, 0);
        assertEquals(NavCodes.NO_PATH, new NavPlanner(FIXED).plan(lava.world(), request(lava, START, 3, 64, 0,
                BlockFace.WEST, standard(20000, 250L), false)).diagnosticCode());
    }

    private static Terrain gap() {
        Terrain t = new Terrain().air(0, 2, 64, 67, 0, 0).solid(0, 63, 0).solid(2, 63, 0).solid(3, 64, 0);
        return t;
    }

    @Test
    void gapRequiresRealFlightAndPolicyOrAbilityDenialNeverProducesFlyEdge() {
        Terrain t = gap();
        Set<MoveKind> all = EnumSet.allOf(MoveKind.class);
        Path noAbility = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                policy(all, 20000, 250L, true), false));
        assertEquals(NavCodes.NO_PATH, noAbility.diagnosticCode());
        assertTrue(noAbility.nodes().isEmpty());
        Path flown = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                policy(all, 20000, 250L, true), true));
        assertEquals(NavigationStatus.PLANNED, flown.status(), flown.diagnosticCode());
        assertEquals(List.of(MoveKind.WALK, MoveKind.FLY, MoveKind.FLY),
                flown.nodes().stream().map(PathNode::move).toList());
        assertEquals(2.0d, flown.standingSpot().cost());
        Set<MoveKind> noFly = EnumSet.allOf(MoveKind.class);
        noFly.remove(MoveKind.FLY);
        Path denied = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                policy(noFly, 20000, 250L, true), true));
        assertEquals(NavCodes.POLICY_UNSUPPORTED, denied.diagnosticCode());
        assertTrue(denied.nodes().isEmpty());
        assertTrue(new NavMoveGenerator(t.world(), policy(all, 20000, 250L, true), false)
                .moves(new NavMoveGenerator.State(0, 0, 64.0d)).stream().noneMatch(m -> m.kind() == MoveKind.FLY));
        Terrain walled = gap().solid(1, 65, 0).solid(1, 66, 0).solid(1, 67, 0);
        Path blockedFlight = new NavPlanner(FIXED).plan(walled.world(), request(walled, START, 3, 64, 0,
                BlockFace.WEST, policy(all, 20000, 250L, true), true));
        assertEquals(NavCodes.NO_PATH, blockedFlight.diagnosticCode(),
                "flight remains usable only through collision-free cells with loaded clearance");
        assertTrue(blockedFlight.nodes().isEmpty());
        Path probeCannotFlyEither = new NavPlanner(FIXED).plan(walled.world(), request(walled, START, 3, 64, 0,
                BlockFace.WEST, policy(noFly, 20000, 250L, true), true));
        assertEquals(NavCodes.NO_PATH, probeCannotFlyEither.diagnosticCode(),
                "016 is returned only when enabling flight would actually reach the goal");
    }

    @Test
    void nodeAndMillisBudgetsReturn001Never012AndNeverPartialPath() {
        Terrain t = corridor();
        Path tiny = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(1, 250L), false));
        assertEquals(NavigationStatus.FAILED, tiny.status());
        assertEquals(NavCodes.BUDGET, tiny.diagnosticCode());
        assertTrue(tiny.nodes().isEmpty());
        Path enough = new NavPlanner(FIXED).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(3, 250L), false));
        assertEquals(NavigationStatus.PLANNED, enough.status(), enough.diagnosticCode());
        Clock ticking = new Clock() {
            long calls;
            @Override public long epochMillis() { return 0L; }
            @Override public long monotonicNanos() { return (calls++) * 2_000_000L; }
        };
        Path timed = new NavPlanner(ticking).plan(t.world(), request(t, START, 3, 64, 0, BlockFace.WEST,
                standard(20000, 1L), false));
        assertEquals(NavCodes.BUDGET, timed.diagnosticCode());
        assertTrue(timed.nodes().isEmpty());
        assertFalse(NavCodes.BUDGET.equals(NavCodes.NO_PATH));
    }

    @Test
    void sameRequestAndReversedNeighborInsertionProduceIdenticalPathNodesCostsId() {
        Terrain t = corridor();
        NavigationRequest req = request(t, START, 3, 64, 0, BlockFace.WEST, standard(20000, 250L), false);
        NavPlanner planner = new NavPlanner(FIXED);
        Path first = planner.plan(t.world(), req);
        Path again = planner.plan(t.world(), req);
        Path reversed = planner.plan(t.world(REV, 0, true), req);
        assertEquals(first, again);
        assertEquals(first, reversed);
        assertEquals("nav:req-1:11", first.pathId());
        assertEquals(first.nodes().stream().map(PathNode::move).toList(),
                reversed.nodes().stream().map(PathNode::move).toList());
        assertEquals(first.standingSpot().cost(), reversed.standingSpot().cost());
        assertNotEquals("", first.pathId());
    }

    @Test
    void staleRevisionOrDimensionMismatchFails007WithoutPathNodes() {
        Terrain t = corridor();
        NavPlanner planner = new NavPlanner(FIXED);
        NavigationRequest req = request(t, START, 3, 64, 0, BlockFace.WEST, standard(20000, 250L), false);
        Path stale = planner.plan(new NavWorld(REV + 1, 0, t.world().blocks()), req);
        assertEquals(NavigationStatus.FAILED, stale.status());
        assertEquals(NavCodes.STALE, stale.diagnosticCode());
        assertTrue(stale.nodes().isEmpty());
        Path wrongDim = planner.plan(new NavWorld(REV, 1, t.world().blocks()), req);
        assertEquals(NavCodes.STALE, wrongDim.diagnosticCode());
        WorldPos otherDimStart = new WorldPos(1, START.pos());
        NavigationRequest wrongReq = new NavigationRequest("req-dim", 1L, req.snapshot(), otherDimStart,
                req.target(), req.policy());
        assertEquals(NavCodes.STALE, planner.plan(t.world(), wrongReq).diagnosticCode());
        Observation uncertain = new Observation(5L, REV, "test", Confidence.UNKNOWN);
        WorldSnapshot weak = new WorldSnapshot(REV, 0, 5L, uncertain, req.snapshot().player(), List.of(), List.of());
        NavigationRequest weakReq = new NavigationRequest("req-weak", 1L, weak, START, req.target(), req.policy());
        assertEquals(NavCodes.STALE, planner.plan(t.world(), weakReq).diagnosticCode(),
                "estimated/unknown snapshot confidence cannot authorize a planned path");
    }

    @Test
    void unloadedStartMiddleOrTargetNeverBecomesAirOrGuessedSuccess() {
        NavPlanner planner = new NavPlanner(FIXED);
        MovementPolicy policy = standard(20000, 250L);
        Terrain startMissing = corridor().unloaded(0, 64, 0);
        Path noStart = planner.plan(startMissing.world(), request(startMissing, START, 3, 64, 0,
                BlockFace.WEST, policy, false));
        assertEquals(NavigationStatus.FAILED, noStart.status());
        assertEquals(NavCodes.NO_PATH, noStart.diagnosticCode());
        assertTrue(noStart.nodes().isEmpty());
        Terrain middleMissing = corridor().unloaded(1, 64, 0);
        Path noMiddle = planner.plan(middleMissing.world(), request(middleMissing, START, 3, 64, 0,
                BlockFace.WEST, policy, false));
        assertEquals(NavCodes.NO_PATH, noMiddle.diagnosticCode());
        assertTrue(noMiddle.nodes().isEmpty());
        Terrain targetMissing = corridor().unloaded(3, 64, 0);
        Path noTarget = planner.plan(targetMissing.world(), request(targetMissing, START, 3, 64, 0,
                BlockFace.WEST, policy, false));
        assertEquals(NavCodes.NO_STANDING, noTarget.diagnosticCode());
        assertTrue(noTarget.nodes().isEmpty());
        assertNull(noTarget.standingSpot());
    }
}
