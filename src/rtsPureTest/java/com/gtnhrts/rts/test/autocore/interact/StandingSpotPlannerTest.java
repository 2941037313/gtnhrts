package com.gtnhrts.rts.test.autocore.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.autocore.interact.Aabb;
import com.gtnhrts.rts.autocore.interact.BlockShape;
import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import com.gtnhrts.rts.autocore.interact.TargetReachRequest;
import com.gtnhrts.rts.autocore.interact.TargetReachabilityPlanner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class StandingSpotPlannerTest {
    private static final Observation OBS = new Observation(5L, 7L, "test", Confidence.OBSERVED);
    private static final WorldPos TARGET = new WorldPos(0, new BlockPos(0, 65, 0));
    private static final WorldPos PLAYER_FEET = new WorldPos(0, new BlockPos(0, 65, -2));

    private static BlockView block(int x, int y, int z, String id, boolean passable, boolean sight) {
        Set<String> tags = id.equals("minecraft:air") ? Set.of("rts:air", "rts:replaceable") : Set.of();
        return new BlockView(new BlockPos(x, y, z), id, "m0", true, passable, !passable, sight,
                !passable, passable, tags, OBS);
    }

    private static final class Scene {
        final Map<BlockPos, BlockView> blocks = new LinkedHashMap<>();
        Scene() {
            for (int x = -6; x <= 6; x++) {
                for (int z = -6; z <= 6; z++) {
                    blocks.put(new BlockPos(x, 64, z), block(x, 64, z, "minecraft:stone", false, true));
                    for (int y = 65; y <= 67; y++) {
                        if (x == 0 && y == 65 && z == 0) continue;
                        blocks.put(new BlockPos(x, y, z), block(x, y, z, "minecraft:air", true, false));
                    }
                }
            }
            blocks.put(TARGET.pos(), block(0, 65, 0, "test:machine", false, true));
        }
        Scene put(BlockView value) {
            blocks.put(value.pos(), value);
            return this;
        }
        Scene remove(int x, int y, int z) {
            blocks.remove(new BlockPos(x, y, z));
            return this;
        }
        WorldSnapshot view() {
            return new WorldSnapshot(7L, 0, 5L, OBS,
                    new PlayerView(new WorldPos(0, new BlockPos(0, 66, -2)), PLAYER_FEET,
                            BlockFace.SOUTH, true, false, 0L), new ArrayList<>(blocks.values()), List.of());
        }
    }

    private static BlockShape fullShape() {
        Aabb cube = new Aabb(0, 65, 0, 1, 66, 1);
        return new BlockShape(TARGET, List.of(cube), List.of(cube), List.of());
    }

    private static TargetReachRequest request(BlockShape shape) {
        return new TargetReachRequest(TARGET, "test:machine", 4500L, shape);
    }

    @Test
    void localSafeSpotsAreDeduplicatedOrderedBoundedAndRepeatable() {
        WorldSnapshot view = new Scene().view();
        TargetReachRequest request = request(fullShape());
        TargetReachabilityPlanner planner = new TargetReachabilityPlanner();
        List<StandingSpot> first = planner.standingSpots(view, request, ReachPolicy.defaults());
        List<StandingSpot> second = planner.standingSpots(view, request, ReachPolicy.defaults());
        assertEquals(first, second);
        assertEquals(8, first.size(), "default maxStandingCandidates caps aggregate results");
        StandingSpot top = first.get(0);
        assertEquals(new BlockPos(0, 66, 0), top.feet().pos());
        assertEquals(0.25d, top.cost(), 0.000001d);
        assertEquals(0, top.feet().dimension());
        for (int i = 1; i < first.size(); i++) {
            assertTrue(first.get(i - 1).cost() <= first.get(i).cost());
            if (first.get(i - 1).cost() == first.get(i).cost()) {
                assertTrue(compareFeet(first.get(i - 1).feet().pos(), first.get(i).feet().pos()) < 0);
            }
        }
        for (StandingSpot spot : first) {
            BlockPos feet = spot.feet().pos();
            int dx = feet.x();
            int dy = feet.y() - 65;
            int dz = feet.z();
            assertTrue(Math.abs(dx) <= 5 && Math.abs(dz) <= 5 && Math.abs(dy) <= 2);
            double base = Math.sqrt((double) dx * dx + (double) dz * dz) + 0.25d * Math.abs(dy);
            assertEquals(base, spot.cost(), 0.000001d, "aggregate standingSpots has no face penalty");
            assertTrue(Double.isFinite(spot.eyeReach()) && spot.eyeReach() > 0.0d && spot.eyeReach() <= 4.5d);
            assertTrue(spot.eyeReach() * 1000.0d <= 4500.0d);
        }
        assertTrue(first.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(1, 65, 0))));
        StandingSpot west = first.stream().filter(s -> s.feet().pos().equals(new BlockPos(-1, 65, -1)))
                .findFirst().orElseThrow();
        assertEquals(BlockFace.EAST, west.facing());
        assertTrue(first.stream().allMatch(s -> s.cost() >= 0.0d));
        int wider = new TargetReachabilityPlanner().standingSpots(view, request,
                new ReachPolicy(4500L, 1.62, 5, 2, 20, 6, 0.001)).size();
        assertTrue(wider > 8 && wider <= 20, "configured width permits more than default 8");
    }

    @Test
    void configuredCandidateLimitCapsSortedAggregateWithoutMutatingView() {
        WorldSnapshot view = new Scene().view();
        int before = view.blocks().size();
        List<StandingSpot> two = new TargetReachabilityPlanner().standingSpots(view, request(fullShape()),
                new ReachPolicy(4500L, 1.62, 5, 2, 2, 6, 0.001));
        assertEquals(2, two.size());
        assertEquals(0.25d, two.get(0).cost(), 0.000001d);
        assertEquals(1.0d, two.get(1).cost(), 0.000001d);
        assertEquals(before, view.blocks().size());
        assertEquals(7L, view.revision());
    }

    @Test
    void entityOccupancyExcludesIntersectingSafeSpotsAndDetachedNoSpotsReturns002() {
        Scene occupied = new Scene().put(block(-1, 66, 0, "minecraft:stone", false, true));
        List<StandingSpot> spots = new TargetReachabilityPlanner().standingSpots(occupied.view(),
                request(fullShape()), ReachPolicy.defaults());
        assertFalse(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(-1, 65, 0))),
                "stone at head height intersects and removes the candidate");
        assertTrue(spots.stream().noneMatch(s -> s.feet().pos().equals(new BlockPos(-1, 65, 0))));

        Scene detached = new Scene();
        detached.blocks.clear();
        detached.put(block(0, 65, 0, "test:machine", false, true));
        detached.put(block(0, 66, 0, "minecraft:air", true, false));
        detached.put(block(0, 67, 0, "minecraft:air", true, false));
        Aabb topEntity = new Aabb(0.1d, 66.0d, 0.1d, 0.9d, 67.8d, 0.9d);
        BlockShape occupiedTop = new BlockShape(TARGET, List.of(new Aabb(0, 65, 0, 1, 66, 1)),
                List.of(new Aabb(0, 65, 0, 1, 66, 1)), List.of(topEntity));
        var verdict = new TargetReachabilityPlanner().resolve(detached.view(), request(occupiedTop),
                BlockFace.WEST, ReachPolicy.defaults());
        assertEquals("RTS-INT-002", verdict.code());
        assertEquals("0", verdict.evidence().get("stand.count"));
        assertTrue(verdict.candidates().isEmpty());
        assertTrue(verdict.selected() == null);
    }

    @Test
    void expandedTargetCollisionRemovesIntersectingFootHeadCandidateButOthersRemain() {
        Scene expanded = new Scene();
        Aabb wide = new Aabb(0, 65, 0, 1.6, 66, 1);
        BlockShape shape = new BlockShape(TARGET, List.of(wide), List.of(wide), List.of());
        List<StandingSpot> spots = new TargetReachabilityPlanner().standingSpots(expanded.view(),
                request(shape), new ReachPolicy(4500L, 1.62, 5, 2, 50, 6, 0.001));
        assertFalse(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(1, 65, 0))));
        assertTrue(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(-1, 65, 0))));
        assertTrue(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(0, 66, 0))));
    }

    @Test
    void missingSupportOrUnloadedAndHeadBlockedCandidatesAreExcluded() {
        Scene blocked = new Scene().put(block(0, 66, -1, "minecraft:stone", false, true))
                .remove(1, 64, 0);
        List<StandingSpot> spots = new TargetReachabilityPlanner().standingSpots(blocked.view(),
                request(fullShape()), ReachPolicy.defaults());
        assertFalse(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(0, 65, -1))));
        assertFalse(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(1, 65, 0))));
        assertTrue(spots.stream().anyMatch(s -> s.feet().pos().equals(new BlockPos(-1, 65, 0))));
        assertThrows(IllegalArgumentException.class, () -> new TargetReachabilityPlanner().standingSpots(null,
                request(fullShape()), ReachPolicy.defaults()));
        assertThrows(IllegalArgumentException.class, () -> new ReachPolicy(4500, 1.62, 5, 2, 0, 6, 0.001));
        assertThrows(IllegalArgumentException.class, () -> new Aabb(0, 0, 0, 1, Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> new Aabb(2, 0, 0, 1, 1, 1));
    }

    private static int compareFeet(BlockPos a, BlockPos b) {
        int c = Integer.compare(a.x(), b.x());
        if (c != 0) return c;
        c = Integer.compare(a.y(), b.y());
        return c != 0 ? c : Integer.compare(a.z(), b.z());
    }
}
