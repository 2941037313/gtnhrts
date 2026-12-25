package com.gtnhrts.rts.test.autocore.nav;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavCodes;
import com.gtnhrts.rts.autocore.nav.NavCollision;
import com.gtnhrts.rts.autocore.nav.NavHeuristic;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import com.gtnhrts.rts.autocore.nav.NavWorldBuilder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class NavWorldModelTest {
    private static final BlockPos FEET = new BlockPos(0, 64, 0);
    private static final Observation OBS = new Observation(5L, 7L, "fake", Confidence.OBSERVED);

    private static BlockView view(BlockPos pos, boolean loaded) {
        return new BlockView(pos, "test:block", "state=0", loaded, true, true, false, false, true,
                java.util.Set.of(), OBS);
    }

    private static NavBlock air(BlockPos pos, boolean loaded) {
        return new NavBlock(pos, loaded, List.of(), false, false, false, false, false, false, "test:air");
    }

    private static NavBlock fullCube(BlockPos pos) {
        return new NavBlock(pos, true, List.of(new NavAabb(0, 0, 0, 1, 1, 1)), false, false, false,
                false, false, true, "test:stone");
    }

    private static NavWorld world(NavBlock... blocks) {
        return new NavWorld(7L, 0, List.of(blocks));
    }

    @Test
    void aabbClosedBoxRequiresFinitePositiveVolumeAndDetectsIntersection() {
        NavAabb one = new NavAabb(0, 0, 0, 1, 1, 1);
        assertTrue(one.intersects(new NavAabb(0.5, 0.5, 0.5, 1.5, 1.5, 1.5)));
        assertFalse(one.intersects(new NavAabb(1, 0, 0, 2, 1, 1)), "touching faces do not overlap volume");
        assertFalse(one.intersects(null));
        assertEquals(new NavAabb(2, 3, 4, 3, 4, 5), one.offset(2, 3, 4));
        assertThrows(IllegalArgumentException.class, () -> new NavAabb(0, 0, 0, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new NavAabb(0, 0, 0, 1, 1, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new NavAabb(1, 0, 0, 0, 1, 1));
    }

    @Test
    void worldIsImmutableAndMissingOrUnloadedBlockNeverLooksLikeLoadedAir() {
        List<NavBlock> input = new ArrayList<>();
        input.add(air(FEET, true));
        NavWorld world = new NavWorld(7L, 0, input);
        input.clear();
        assertEquals(1, world.blocks().size());
        assertThrows(UnsupportedOperationException.class, () -> world.blocks().clear());
        assertTrue(world.blockAt(FEET).isPresent());
        assertTrue(world.blockAt(new BlockPos(9, 9, 9)).isEmpty());
        assertTrue(air(FEET, true).passableAir());
        assertFalse(air(FEET, false).passableAir());
        assertThrows(IllegalArgumentException.class, () -> new NavWorld(-1L, 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new NavWorld(0L, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new NavBlock(FEET, true, null, false, false,
                false, false, false, false, "x"));
        assertThrows(IllegalArgumentException.class, () -> new NavBlock(FEET, true, List.of(new NavAabb(0, 0, 0, 1, 1, 1)),
                false, false, false, false, false, false, null));
    }

    @Test
    void builderUsesInjectedShapesOnlyAndPreservesSnapshotRevisionDimensionAndTick() {
        List<BlockView> views = List.of(view(FEET, true), view(new BlockPos(0, 65, 0), true));
        WorldPos feet = new WorldPos(0, FEET);
        PlayerView player = new PlayerView(new WorldPos(0, new BlockPos(0, 65, 0)), feet,
                BlockFace.NORTH, true, false, 0L);
        WorldSnapshot snapshot = new WorldSnapshot(7L, 0, 5L, OBS, player, views, List.of());
        List<Long> ticks = new ArrayList<>();
        NavWorld built = NavWorldBuilder.build(snapshot, (v, tick) -> {
            ticks.add(tick);
            return air(v.pos(), v.loaded());
        });
        assertEquals(7L, built.worldRevision());
        assertEquals(0, built.dimension());
        assertEquals(List.of(5L, 5L), ticks);
        assertEquals(2, built.blocks().size());
        assertTrue(built.blockAt(FEET).orElseThrow().passableAir());
        assertTrue(NavCollision.fits(built, feet));
    }

    @Test
    void unloadedOrMissingBlocksAreNeverStandableOrPassableAir() {
        NavWorld onlyFeet = world(air(FEET, true));
        assertFalse(NavCollision.fits(onlyFeet, new WorldPos(0, FEET)), "missing head block is unknown, not air");
        NavWorld unloadedHead = world(air(FEET, true), air(new BlockPos(0, 65, 0), false));
        assertFalse(NavCollision.fits(unloadedHead, new WorldPos(0, FEET)));
        NavWorld unloadedFeet = world(air(FEET, false), air(new BlockPos(0, 65, 0), true));
        assertFalse(NavCollision.fits(unloadedFeet, new WorldPos(0, FEET)));
        NavWorld bothAir = world(air(FEET, true), air(new BlockPos(0, 65, 0), true));
        assertTrue(NavCollision.fits(bothAir, new WorldPos(0, FEET)));
        assertFalse(NavCollision.fits(bothAir, new WorldPos(1, FEET)), "other dimension is not same world");
        assertFalse(NavCollision.fits(bothAir, null));
    }

    @Test
    void collisionBoxesUseInjectedRealShapeNotBlockIdAndBlockPassageConservatively() {
        NavBlock slab = new NavBlock(FEET, true, List.of(new NavAabb(0, 0, 0, 1, 0.5, 1)), false, false,
                false, false, false, false, "test:stone");
        NavBlock headAir = air(new BlockPos(0, 65, 0), true);
        NavWorld slabWorld = world(slab, headAir);
        assertFalse(NavCollision.fits(slabWorld, new WorldPos(0, FEET)),
                "a half slab occupies the integer feet cell; elevated stand position is not invented here");
        NavBlock stairs = new NavBlock(FEET, true, List.of(new NavAabb(0, 0, 0, 1, 0.5, 1),
                new NavAabb(0, 0.5, 0, 1, 1, 0.5)), false, false, false, false, false, false, "test:stone");
        assertFalse(NavCollision.fits(world(stairs, headAir), new WorldPos(0, FEET)),
                "partial upper box intersects player; ID alone is never used");
        NavBlock wall = fullCube(FEET);
        assertFalse(NavCollision.fits(world(wall, headAir), new WorldPos(0, FEET)));
        assertEquals(0.6d, NavCollision.PLAYER_WIDTH);
        assertEquals(1.8d, NavCollision.PLAYER_HEIGHT);
        assertEquals(1.62d, NavCollision.EYE_HEIGHT);
    }

    @Test
    void builderRejectsNullDuplicateWrongPosAndThrowingShapeSourceAsModelErrors() {
        WorldSnapshot snapshot = new WorldSnapshot(7L, 0, 5L, OBS,
                new PlayerView(new WorldPos(0, FEET), new WorldPos(0, FEET), BlockFace.NORTH, true, false, 0L),
                List.of(view(FEET, true)), List.of());
        assertThrows(IllegalArgumentException.class, () -> NavWorldBuilder.build(null, (v, t) -> air(v.pos(), v.loaded())));
        assertThrows(IllegalArgumentException.class, () -> NavWorldBuilder.build(snapshot, null));
        assertThrows(IllegalArgumentException.class, () -> NavWorldBuilder.build(snapshot,
                (v, t) -> air(new BlockPos(99, 0, 0), true)));
        assertThrows(IllegalArgumentException.class, () -> NavWorldBuilder.build(snapshot, (v, t) -> null));
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> NavWorldBuilder.build(snapshot,
                (v, t) -> { throw new IllegalStateException("secret raw geometry path"); }));
        assertEquals("RTS-INT-007 shape source unavailable", thrown.getMessage());
        assertFalse(thrown.getMessage().contains("secret"));
        assertEquals(NavCodes.MODEL_INVALID, "RTS-NAV-003");
    }

    @Test
    void heuristicIsManhattanTimesHalfAndDimensionMismatchIsInfinite() {
        assertEquals(0.0d, NavHeuristic.estimate(new WorldPos(0, FEET), new WorldPos(0, FEET)));
        assertEquals(2.0d, NavHeuristic.estimate(new WorldPos(0, FEET), new WorldPos(0, new BlockPos(2, 66, 0))));
        assertEquals(Double.POSITIVE_INFINITY,
                NavHeuristic.estimate(new WorldPos(0, FEET), new WorldPos(-1, FEET)));
        assertEquals(Double.POSITIVE_INFINITY, NavHeuristic.estimate(null, new WorldPos(0, FEET)));
        assertEquals("RTS-NAV-001", NavCodes.BUDGET);
        assertEquals("RTS-NAV-002", NavCodes.LOADED_BOUNDARY);
        assertEquals("RTS-INT-012", NavCodes.NO_PATH);
        assertFalse(NavCodes.POLICY_UNSUPPORTED.equals(NavCodes.NO_PATH));
    }
}
