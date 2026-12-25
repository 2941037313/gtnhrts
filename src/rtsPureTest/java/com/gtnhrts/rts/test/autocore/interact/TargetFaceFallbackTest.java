package com.gtnhrts.rts.test.autocore.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import com.gtnhrts.rts.autocore.interact.BlockShape;
import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import com.gtnhrts.rts.autocore.interact.ReachabilityVerdict;
import com.gtnhrts.rts.autocore.interact.TargetReachRequest;
import com.gtnhrts.rts.autocore.interact.TargetReachabilityPlanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class TargetFaceFallbackTest {
    private static final Observation OBS = new Observation(5L, 7L, "test", Confidence.OBSERVED);
    private static final WorldPos TARGET = new WorldPos(0, new BlockPos(0, 65, 0));
    private static final Aabb CUBE = new Aabb(0, 65, 0, 1, 66, 1);
    private static final Aabb TOP_PLANE = new Aabb(0, 66, 0, 1, 66, 1);

    private static WorldSnapshot world() {
        List<BlockView> blocks = new ArrayList<>();
        for (int x = -6; x <= 6; x++) {
            for (int z = -6; z <= 6; z++) {
                blocks.add(view(x, 64, z, "minecraft:stone", false, true));
                for (int y = 65; y <= 67; y++) {
                    if (x == 0 && y == 65 && z == 0) continue;
                    blocks.add(view(x, y, z, "minecraft:air", true, false));
                }
            }
        }
        blocks.add(view(0, 65, 0, "test:machine", false, true));
        WorldPos feet = new WorldPos(0, new BlockPos(0, 65, -2));
        PlayerView player = new PlayerView(new WorldPos(0, new BlockPos(0, 66, -2)), feet,
                BlockFace.SOUTH, true, false, 0L);
        return new WorldSnapshot(7L, 0, 5L, OBS, player, blocks, List.of());
    }

    private static BlockView view(int x, int y, int z, String id, boolean passable, boolean sight) {
        Set<String> tags = id.equals("minecraft:air") ? Set.of("rts:air", "rts:replaceable") : Set.of();
        return new BlockView(new BlockPos(x, y, z), id, "m0", true, passable, !passable, sight,
                !passable, passable, tags, OBS);
    }

    private static TargetReachRequest topOnly() {
        BlockShape shape = new BlockShape(TARGET, List.of(TOP_PLANE), List.of(CUBE), List.of());
        return new TargetReachRequest(TARGET, "test:machine", 4500L, shape);
    }

    private static TargetReachRequest fullCube() {
        BlockShape shape = new BlockShape(TARGET, List.of(CUBE), List.of(CUBE), List.of());
        return new TargetReachRequest(TARGET, "test:machine", 4500L, shape);
    }

    @Test
    void onlyTopClickablePreferredWestFallsBackInEnumOrderToUp() {
        WorldSnapshot view = world();
        ReachabilityVerdict verdict = new TargetReachabilityPlanner().resolve(view, topOnly(), BlockFace.WEST,
                ReachPolicy.defaults());
        assertTrue(verdict.success(), verdict.code() + " " + verdict.evidence());
        assertEquals(List.of(BlockFace.WEST, BlockFace.DOWN, BlockFace.UP), verdict.triedFaces());
        assertEquals("UP", verdict.evidence().get("face"));
        assertEquals("true", verdict.evidence().get("face.fallback"));
        assertNotNull(verdict.selected());
        assertEquals(new BlockPos(0, 66, 0), verdict.selected().feet().pos());
        assertEquals(0.75d, verdict.selected().cost(), 0.000001d);
        assertEquals(0.25d + 0.5d, verdict.selected().cost(), 0.000001d,
                "UP is not preferred so adds the 0.5 face penalty");
        assertEquals(0.5d, verdict.selected().aimX(), 0.000001d);
        assertEquals(66.0d, verdict.selected().aimY(), 0.000001d);
        assertEquals(0.5d, verdict.selected().aimZ(), 0.000001d);
        assertEquals(1.62d, verdict.selected().eyeReach(), 0.000001d);
    }

    @Test
    void preferredAvailableTopFaceWinsWithoutFallbackOrPenalty() {
        ReachabilityVerdict verdict = new TargetReachabilityPlanner().resolve(world(), topOnly(), BlockFace.UP,
                ReachPolicy.defaults());
        assertTrue(verdict.success());
        assertEquals("UP", verdict.evidence().get("face"));
        assertEquals("false", verdict.evidence().get("face.fallback"));
        assertEquals(List.of(BlockFace.UP), verdict.triedFaces());
        assertEquals(new BlockPos(0, 66, 0), verdict.selected().feet().pos());
        assertEquals(0.25d, verdict.selected().cost(), 0.000001d);
    }

    @Test
    void faceSearchStopsAtConfiguredMaxBeforeReachingOnlyUsableTop() {
        ReachabilityVerdict stopped = new TargetReachabilityPlanner().resolve(world(), topOnly(), BlockFace.WEST,
                new ReachPolicy(4500L, 1.62, 5, 2, 8, 2, 0.001));
        assertEquals("RTS-INT-003", stopped.code());
        assertEquals(List.of(BlockFace.WEST, BlockFace.DOWN), stopped.triedFaces());
        assertTrue(stopped.candidates().isEmpty());
        assertFalse(stopped.success());
        ReachabilityVerdict allowed = new TargetReachabilityPlanner().resolve(world(), topOnly(), BlockFace.WEST,
                new ReachPolicy(4500L, 1.62, 5, 2, 8, 3, 0.001));
        assertTrue(allowed.success());
        assertEquals("UP", allowed.evidence().get("face"));
        assertEquals(List.of(BlockFace.WEST, BlockFace.DOWN, BlockFace.UP), allowed.triedFaces());
    }

    @Test
    void clickPointIsNearestInsetPointOnFullCubeWestFace() {
        ReachabilityVerdict verdict = new TargetReachabilityPlanner().resolve(world(), fullCube(), BlockFace.WEST,
                ReachPolicy.defaults());
        assertTrue(verdict.success(), verdict.code() + " " + verdict.evidence());
        assertNotNull(verdict.selected());
        WorldPos first = verdict.selected().feet();
        assertEquals(new BlockPos(-1, 65, 0), first.pos());
        assertEquals(BlockFace.EAST, verdict.selected().facing());
        assertEquals(0.0d, verdict.selected().aimX(), 0.000001d);
        assertEquals(65.999d, verdict.selected().aimY(), 0.000001d, "one 0.001 inset below top edge");
        assertEquals(0.5d, verdict.selected().aimZ(), 0.000001d);
        double expected = Math.sqrt(0.5d * 0.5d + (66.62d - 65.999d) * (66.62d - 65.999d));
        assertEquals(expected, verdict.selected().eyeReach(), 0.000001d);
        assertEquals(1.0d, verdict.selected().cost(), 0.000001d);
        assertEquals("WEST", verdict.evidence().get("face"));
        assertTrue(verdict.candidates().size() > 1 && verdict.candidates().size() <= 8);
        assertEquals(verdict.selected(), verdict.candidates().get(0));
    }

    @Test
    void nonPreferredFaceFallbackCostPenaltyOrdersOnlyWinningFaceCandidates() {
        ReachabilityVerdict west = new TargetReachabilityPlanner().resolve(world(), fullCube(), BlockFace.WEST,
                ReachPolicy.defaults());
        ReachabilityVerdict north = new TargetReachabilityPlanner().resolve(world(), fullCube(), BlockFace.NORTH,
                ReachPolicy.defaults());
        assertTrue(west.success() && north.success());
        assertEquals("NORTH", north.evidence().get("face"));
        assertEquals("false", north.evidence().get("face.fallback"));
        assertNotNull(west.selected());
        assertNotNull(north.selected());
        // The preferred face pays no 0.5 penalty; each chosen side's nearest cardinal candidate
        // has base horizontal cost 1.0. Non-preferred fallback penalties are covered by UP above.
        assertEquals(1.0d, west.selected().cost(), 0.000001d);
        assertEquals(1.0d, north.selected().cost(), 0.000001d);
        assertNotEquals(west.selected().feet(), north.selected().feet());
        assertTrue(west.selected().eyeReach() <= 4.5d && north.selected().eyeReach() <= 4.5d);
        for (int i = 1; i < north.candidates().size(); i++) {
            assertTrue(north.candidates().get(i - 1).cost() <= north.candidates().get(i).cost());
        }
    }
}
