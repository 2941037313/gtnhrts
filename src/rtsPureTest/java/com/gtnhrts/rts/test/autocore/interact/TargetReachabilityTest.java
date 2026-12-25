package com.gtnhrts.rts.test.autocore.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.interact.Aabb;
import com.gtnhrts.rts.autocore.interact.AimRay;
import com.gtnhrts.rts.autocore.interact.BlockShape;
import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import com.gtnhrts.rts.autocore.interact.ReachabilityVerdict;
import com.gtnhrts.rts.autocore.interact.TargetReachRequest;
import com.gtnhrts.rts.autocore.interact.TargetReachabilityPlanner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class TargetReachabilityTest {
    private static final Observation OBS = new Observation(5L, 7L, "test", Confidence.OBSERVED);
    private static final WorldPos TARGET = new WorldPos(0, new BlockPos(0, 65, 0));
    private static final WorldPos FEET = new WorldPos(0, new BlockPos(0, 65, -2));

    private static BlockView block(int x, int y, int z, String id, boolean loaded, boolean passable, boolean sight) {
        Set<String> tags = id.equals("minecraft:air") ? Set.of("rts:air", "rts:replaceable") : Set.of();
        return new BlockView(new BlockPos(x, y, z), id, "m0", loaded, passable, loaded && !passable, sight,
                loaded && !passable, passable, tags, loaded ? OBS : new Observation(5L, 7L, "unloaded", Confidence.UNKNOWN));
    }

    private static final class Scene {
        final Map<BlockPos, BlockView> blocks = new LinkedHashMap<>();
        Scene() {
            for (int x = -6; x <= 6; x++) {
                for (int z = -6; z <= 6; z++) {
                    blocks.put(new BlockPos(x, 64, z), block(x, 64, z, "minecraft:stone", true, false, true));
                    for (int y = 65; y <= 67; y++) {
                        if (x == 0 && y == 65 && z == 0) continue;
                        blocks.put(new BlockPos(x, y, z), block(x, y, z, "minecraft:air", true, true, false));
                    }
                }
            }
            blocks.put(TARGET.pos(), block(0, 65, 0, "test:machine", true, false, true));
        }
        Scene put(BlockView value) {
            blocks.put(value.pos(), value);
            return this;
        }
        WorldSnapshot view() {
            return new WorldSnapshot(7L, 0, 5L, OBS,
                    new PlayerView(new WorldPos(0, new BlockPos(0, 66, -2)), FEET,
                            BlockFace.SOUTH, true, false, 0L), new ArrayList<>(blocks.values()), List.of());
        }
    }

    private static BlockShape fullShape() {
        Aabb cube = new Aabb(0, 65, 0, 1, 66, 1);
        return new BlockShape(TARGET, List.of(cube), List.of(cube), List.of());
    }

    private static TargetReachRequest request(long reach) {
        return new TargetReachRequest(TARGET, "test:machine", reach, fullShape());
    }

    private static ReachabilityVerdict plan(WorldSnapshot view, TargetReachRequest request, BlockFace preferred,
            ReachPolicy policy) {
        return new TargetReachabilityPlanner().resolve(view, request, preferred, policy);
    }

    private static WorldSnapshot blockedWestView() {
        Scene scene = new Scene();
        for (int z = -4; z <= 4; z++) {
            for (int y = 65; y <= 67; y++) {
                scene.put(block(-1, y, z, "minecraft:stone", true, false, true));
            }
        }
        return scene.view();
    }

    @Test
    void missingOrUnloadedTargetIs001NotAirAndEmptyClickShapeIs016() {
        Scene missing = new Scene();
        missing.blocks.remove(TARGET.pos());
        ReachabilityVerdict absent = plan(missing.view(), request(4500L), null, ReachPolicy.defaults());
        assertEquals("RTS-INT-001", absent.code());
        assertEquals("targetAbsent", absent.evidence().get("reason"));
        assertTrue(absent.candidates().isEmpty());
        assertNull(absent.selected());

        Scene unloaded = new Scene().put(new BlockView(TARGET.pos(), "", "", false, false, false, false,
                false, false, Set.of("rts:unloaded"), new Observation(5L, 7L, "unloaded", Confidence.UNKNOWN)));
        ReachabilityVerdict unknown = plan(unloaded.view(), request(4500L), null, ReachPolicy.defaults());
        assertEquals("RTS-INT-001", unknown.code());
        assertEquals("targetUnloaded", unknown.evidence().get("reason"));
        assertTrue(unknown.triedFaces().isEmpty());

        BlockShape noClick = new BlockShape(TARGET, List.of(), List.of(new Aabb(0, 65, 0, 1, 66, 1)), List.of());
        TargetReachRequest noClickReq = new TargetReachRequest(TARGET, "test:machine", 4500L, noClick);
        ReachabilityVerdict support = plan(new Scene().view(), noClickReq, BlockFace.WEST, ReachPolicy.defaults());
        assertEquals("RTS-INT-016", support.code());
        assertEquals("noClickShape", support.evidence().get("reason"));
        assertTrue(support.triedFaces().isEmpty());
        assertTrue(support.candidates().isEmpty());
        assertEquals("0", support.evidence().get("stand.count"));
    }

    @Test
    void preferredReachableFaceWinsWithoutFallbackAndIsDeterministic() {
        WorldSnapshot view = new Scene().view();
        TargetReachRequest request = request(4500L);
        TargetReachabilityPlanner planner = new TargetReachabilityPlanner();
        ReachabilityVerdict first = planner.resolve(view, request, BlockFace.WEST, ReachPolicy.defaults());
        ReachabilityVerdict again = planner.resolve(view, request, BlockFace.WEST, ReachPolicy.defaults());
        assertTrue(first.success(), first.code() + " " + first.evidence());
        assertEquals("", first.code());
        assertEquals("WEST", first.evidence().get("face"));
        assertEquals("false", first.evidence().get("face.fallback"));
        assertEquals(List.of(BlockFace.WEST), first.triedFaces());
        assertNotNull(first.selected());
        assertEquals(new BlockPos(-1, 65, 0), first.selected().feet().pos());
        assertEquals(BlockFace.EAST, first.selected().facing());
        assertEquals(1.0d, first.selected().cost(), 0.000001d);
        assertEquals(first, again);
        assertEquals(view.blocks().size(), new Scene().view().blocks().size());
        assertNotNull(first.selected());
        assertTrue(first.candidates().get(0).equals(first.selected()));
        assertEquals(first.candidates(), List.copyOf(first.candidates()));
        assertThrows(UnsupportedOperationException.class, () -> first.candidates().clear());
        assertEquals("RTS-INT-007", plan(new Scene().put(new BlockView(TARGET.pos(), "test:machine", "m0", true,
                false, true, true,true,false, Set.of(), new Observation(5L, 6L, "stale", Confidence.OBSERVED))).view(),
                request, null, ReachPolicy.defaults()).code());
    }

    @Test
    void blockedPreferredFaceFallsBackToAnotherFaceWithEvidence() {
        WorldSnapshot view = blockedWestView();
        ReachabilityVerdict verdict = plan(view, request(4500L), BlockFace.WEST, ReachPolicy.defaults());
        assertTrue(verdict.success(), verdict.code() + " " + verdict.evidence());
        String face = verdict.evidence().get("face");
        assertFalse("WEST".equals(face), "solid wall at head height blocks west-face candidates");
        assertEquals("true", verdict.evidence().get("face.fallback"));
        assertEquals(BlockFace.WEST, verdict.triedFaces().get(0));
        assertTrue(verdict.triedFaces().size() >= 2);
        assertNotNull(verdict.selected());
        assertTrue(verdict.candidates().stream().noneMatch(s -> s.feet().pos().equals(new BlockPos(-1, 65, 0))));
        assertEquals(verdict.selected(), verdict.candidates().get(0));
    }

    @Test
    void allAllowedFacesBlockedOrOutOfReachReturns003Never012AndNoCandidates() {
        WorldSnapshot blockedView = blockedWestView();
        ReachabilityVerdict blocked = plan(blockedView, request(4500L), BlockFace.WEST,
                new ReachPolicy(4500L, 1.62, 5, 2, 8, 1, 0.001));
        assertEquals("RTS-INT-003", blocked.code());
        assertEquals(List.of(BlockFace.WEST), blocked.triedFaces());
        assertEquals("noReachableClickPoint", blocked.evidence().get("reason"));
        assertEquals("true", blocked.evidence().get("ray.blocked"));
        assertTrue(blocked.candidates().isEmpty());
        assertNull(blocked.selected());

        ReachabilityVerdict shortReach = plan(new Scene().view(), request(300L), BlockFace.WEST,
                ReachPolicy.defaults());
        assertEquals("RTS-INT-003", shortReach.code());
        assertEquals("300", shortReach.evidence().get("reach.mm"));
        assertTrue(Integer.parseInt(shortReach.evidence().get("stand.count")) > 0,
                "local safe stands exist but none can touch within effective reach");
        assertEquals(6, shortReach.triedFaces().size());
        assertTrue(shortReach.candidates().isEmpty());
        assertFalse("RTS-INT-012".equals(shortReach.code()));
    }

    @Test
    void rayPhysicsAndValueValidationArePureAndBounded() {
        Aabb cube = new Aabb(0, 65, 0, 1, 66, 1);
        AimRay fromWest = new AimRay(-0.5, 66.0, 0.5, 0.0, 66.0, 0.5);
        AimRay.Hit hit = fromWest.firstHit(List.of(cube)).orElseThrow();
        assertEquals(BlockFace.WEST, hit.face());
        assertEquals(0.5, hit.distance(), 0.0000001d);
        assertEquals(0, hit.boxIndex());
        assertEquals(BlockFace.WEST, fromWest.firstHit(new BlockShape(TARGET, List.of(cube), List.of(), List.of()))
                .orElseThrow().face());
        AimRay fromAbove = new AimRay(0.5, 68.0, 0.5, 0.5, 66.0, 0.5);
        assertEquals(BlockFace.UP, fromAbove.firstHit(List.of(cube)).orElseThrow().face());
        AimRay fromSouth = new AimRay(0.5, 65.5, 2.5, 0.5, 65.5, 1.0);
        assertEquals(BlockFace.SOUTH, fromSouth.firstHit(List.of(cube)).orElseThrow().face());
        assertTrue(fromWest.firstHit(List.of()).isEmpty());
        assertFalse(cube.intersects(new Aabb(1, 65, 0, 2, 66, 1)), "touching faces do not overlap volume");
        assertTrue(cube.intersects(new Aabb(0.5, 65.5, 0.5, 2, 67, 2)));
        assertTrue(cube.contains(0.5, 65.5, 0.5));
        assertTrue(cube.contains(new Aabb(0.2, 65.2, 0.2, 0.8, 65.8, 0.8)));
        assertEquals(1.0d, cube.volume(), 0.000001d);
        assertThrows(IllegalArgumentException.class, () -> new AimRay(0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new AimRay(Double.NaN, 0, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new BlockShape(TARGET, java.util.Arrays.asList((Aabb) null),
                List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new TargetReachRequest(TARGET, "x", 0L, fullShape()));
        assertThrows(IllegalArgumentException.class, () -> new TargetReachRequest(TARGET, "x", 1L,
                new BlockShape(new WorldPos(0, new BlockPos(2, 2, 2)), List.of(cube), List.of(), List.of())));
        Map<String, String> evidence = new LinkedHashMap<>();
        evidence.put("reason", "test");
        ReachabilityVerdict verdict = ReachabilityVerdict.failure("RTS-INT-002", evidence, List.of());
        evidence.put("mutated", "yes");
        assertFalse(verdict.evidence().containsKey("mutated"));
        assertThrows(UnsupportedOperationException.class, () -> verdict.evidence().put("x", "y"));
        assertThrows(IllegalArgumentException.class, () -> new ReachabilityVerdict("", Map.of(), List.of(), null, List.of()));
    }
}
