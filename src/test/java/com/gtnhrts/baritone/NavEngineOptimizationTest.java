package com.gtnhrts.baritone;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.ActionCosts;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.MobilityMath;
import com.gtnhrts.baritone.pathing.MoveType;
import com.gtnhrts.baritone.pathing.PathResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless JUnit 5 regression &amp; optimization tests for {@code nav-v2}
 * (100% decoupled from game client and windowing libraries).
 */
class NavEngineOptimizationTest {

    private enum Cell {
        AIR, SOLID, LAVA
    }

    private static class ConfigurableGridWorld implements IWorldView {
        private final Map<BlockPos3, Cell> cells = new HashMap<>();
        private final int floorY;
        private double speedMultiplier = 1.0D;
        private boolean canFly = false;
        private int minLoadedX = -128, maxLoadedX = 128;
        private int minLoadedZ = -128, maxLoadedZ = 128;

        ConfigurableGridWorld(int floorY) {
            this.floorY = floorY;
        }

        ConfigurableGridWorld withSpeed(double mult) {
            this.speedMultiplier = mult;
            return this;
        }

        ConfigurableGridWorld withFlight(boolean fly) {
            this.canFly = fly;
            return this;
        }

        ConfigurableGridWorld withLoadedBounds(int minX, int maxX, int minZ, int maxZ) {
            this.minLoadedX = minX;
            this.maxLoadedX = maxX;
            this.minLoadedZ = minZ;
            this.maxLoadedZ = maxZ;
            return this;
        }

        void set(int x, int y, int z, Cell c) {
            cells.put(new BlockPos3(x, y, z), c);
        }

        void fill(int x0, int y0, int z0, int x1, int y1, int z1, Cell c) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        set(x, y, z, c);
                    }
                }
            }
        }

        Cell get(int x, int y, int z) {
            Cell c = cells.get(new BlockPos3(x, y, z));
            if (c != null) return c;
            return y <= floorY ? Cell.SOLID : Cell.AIR;
        }

        @Override
        public boolean isLoaded(int x, int z) {
            return x >= minLoadedX && x <= maxLoadedX && z >= minLoadedZ && z <= maxLoadedZ;
        }

        @Override
        public boolean canWalkOn(int x, int y, int z) {
            return get(x, y, z) == Cell.SOLID;
        }

        @Override
        public boolean canWalkThrough(int x, int y, int z) {
            return get(x, y, z) == Cell.AIR;
        }

        @Override
        public boolean isWater(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean isClimbable(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean isDoorOrGate(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean isDangerous(int x, int y, int z) {
            return get(x, y, z) == Cell.LAVA;
        }

        @Override
        public boolean isFallingBlock(int x, int y, int z) {
            return false;
        }

        @Override
        public double getBreakCostTicks(int x, int y, int z) {
            return ActionCosts.COST_INF;
        }

        @Override
        public boolean canPlaceAt(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean allowBreak() {
            return false;
        }

        @Override
        public boolean allowPlace() {
            return false;
        }

        @Override
        public boolean allowSprint() {
            return true;
        }

        @Override
        public int maxFallHeight() {
            return 3;
        }

        @Override
        public double placeBlockPenalty() {
            return 20.0D;
        }

        @Override
        public boolean canFlyOrJetpack() {
            return canFly;
        }

        @Override
        public double movementSpeedMultiplier() {
            return speedMultiplier;
        }
    }

    @Test
    void highSpeedDiagonalBeatsCardinalStaircaseAndAllowsSprintOnDiagonalsAnd45Transitions() {
        // Quantum Leggings (speedMultiplier = 2.2 > sqrt(2)): diagonal MUST divide by speedDiv and beat 2 cardinals!
        ConfigurableGridWorld world = new ConfigurableGridWorld(63).withSpeed(2.2D);
        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(8, 64, 8);

        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(dest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent() && opt.get().reachedGoal);
        PathResult path = opt.get();
        assertEquals(9, path.length(), "8x8 open floor with Quantum speed must take 8 pure diagonal steps, not 16 staircase steps");
        for (MoveType m : path.moves) {
            assertEquals(MoveType.DIAGONAL_SE, m);
        }
        // Sprinting must be enabled along the consistent diagonal run until the final braking window
        assertTrue(MobilityMath.shouldSprintSegment(path, 0, true));
        assertTrue(MobilityMath.shouldSprintSegment(path, 4, true));
        assertFalse(MobilityMath.shouldSprintSegment(path, 6, true), "Must brake within final 3 nodes");

        // Gentle 45-degree octile transition (SE -> SE -> E -> E -> E) MUST keep sprinting enabled!
        List<BlockPos3> octilePos = Arrays.asList(
                new BlockPos3(0, 64, 0),
                new BlockPos3(1, 64, 1),
                new BlockPos3(2, 64, 2),
                new BlockPos3(3, 64, 2),
                new BlockPos3(4, 64, 2),
                new BlockPos3(5, 64, 2)
        );
        List<MoveType> octileMoves = Arrays.asList(
                MoveType.DIAGONAL_SE, MoveType.DIAGONAL_SE,
                MoveType.TRAVERSE_EAST, MoveType.TRAVERSE_EAST, MoveType.TRAVERSE_EAST
        );
        PathResult octilePath = new PathResult(octilePos, octileMoves, Goals.block(octilePos.get(5)), true, 6, 1L);
        assertTrue(MobilityMath.shouldSprintSegment(octilePath, 0, true), "45-degree diagonal->cardinal transition must keep sprint active");
        assertTrue(MobilityMath.shouldSprintSegment(octilePath, 1, true));

        // Sharp 90-degree diagonal turn (NE -> SE) MUST gate high-speed sprinting!
        List<BlockPos3> sharpDiagPos = Arrays.asList(
                new BlockPos3(0, 64, 0),
                new BlockPos3(1, 64, -1),
                new BlockPos3(2, 64, 0),
                new BlockPos3(3, 64, 1),
                new BlockPos3(4, 64, 2)
        );
        PathResult sharpDiagPath = new PathResult(sharpDiagPos, octileMoves.subList(0, 4), Goals.block(sharpDiagPos.get(4)), true, 5, 1L);
        assertFalse(MobilityMath.shouldSprintSegment(sharpDiagPath, 0, true), "90-degree NE->SE turn must disable Quantum sprint");
    }

    @Test
    void diagonalFlightCrossesOpenAirWhenPassableAndBlocksSolidCornerSqueeze() {
        ConfigurableGridWorld voidWorld = new ConfigurableGridWorld(-10).withFlight(true).withSpeed(1.8D);
        // Carve air below y=64 so there is no floor support
        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(4, 64, 4);
        Optional<PathResult> flyOpt = new AStarPathFinder(start, Goals.block(dest), voidWorld).calculate(1000, 2000);
        assertTrue(flyOpt.isPresent() && flyOpt.get().reachedGoal);
        assertEquals(5, flyOpt.get().length(), "Jetpack/creative flight should fly diagonally across open air");

        // Solid corner pillar at (1, 64..65, 0) must still block diagonal corner-clipping even when flying
        MoveType.MoveResult res = new MoveType.MoveResult();
        voidWorld.fill(1, 64, 0, 1, 65, 0, Cell.SOLID);
        MoveType.DIAGONAL_SE.evaluate(voidWorld, 0, 64, 0, res);
        assertTrue(res.cost >= ActionCosts.COST_INF, "Diagonal flight must still reject solid side corner pillars");
    }

    @Test
    void bottomSlabFeetSnappingCornerRadiusLookAheadGatingAndNoFlatWallHop() {
        // 1. Grounded bottom slab (feetY = 63.50) snaps to air node y=64, never inside solid slab y=63!
        assertEquals(64, MobilityMath.computeFeetBlockY(63.50D, true));
        assertEquals(64, MobilityMath.computeFeetBlockY(63.875D, true));  // Soul sand / chest
        assertEquals(64, MobilityMath.computeFeetBlockY(64.0625D, true)); // Carpet
        assertEquals(64, MobilityMath.computeFeetBlockY(64.52D, false));  // Mid-air jump does not round up prematurely

        // 2. Step Y matching accepts grounded half-slabs (|63.50 - 64| = 0.50 <= 0.56)
        assertTrue(MobilityMath.isYMatchedForStep(63.50D, 64, 64));
        assertTrue(MobilityMath.isYMatchedForStep(63.50D, 63, 64));
        assertFalse(MobilityMath.isYMatchedForStep(63.00D, 63, 64));

        // 3. Tight <= 0.24m arrival radius & lookAhead gating on 90-degree corners
        List<BlockPos3> pillarTurn = Arrays.asList(
                new BlockPos3(0, 64, 1),
                new BlockPos3(0, 64, 0), // 90-degree corner vertex around pillar at (1,64,1)
                new BlockPos3(1, 64, 0),
                new BlockPos3(2, 64, 0)
        );
        List<MoveType> turnMoves = Arrays.asList(MoveType.TRAVERSE_NORTH, MoveType.TRAVERSE_EAST, MoveType.TRAVERSE_EAST);
        PathResult turnPath = new PathResult(pillarTurn, turnMoves, Goals.block(pillarTurn.get(3)), true, 4, 1L);

        assertTrue(MobilityMath.isSharpTurnAtVertex(turnPath, 1));
        assertFalse(MobilityMath.isSharpTurnAtVertex(turnPath, 2));
        assertEquals(0.24D, MobilityMath.computeSegmentArrivalRadius(turnPath, 0, 0.80D, true), 1e-6,
                "90-degree corner vertex must clamp arrival radius to <= 0.24m even at Quantum speed");
        assertTrue(MobilityMath.computeSegmentArrivalRadius(turnPath, 1, 0.80D, true) >= 0.55D,
                "Collinear segment after clearing corner keeps smooth high-speed radius");
        assertEquals(1, MobilityMath.maxSafeLookAheadIndex(turnPath, 0),
                "LookAhead from index 0 must NOT skip across 90-degree corner vertex 1 to index 2");
        assertEquals(0.24D, MobilityMath.computeLookAheadRadiusForNode(turnPath, 0, 1, 0.80D, true), 1e-6);

        // 4. Jump guard: NO bunny-hopping on bottom slabs or flat 2-block wall collisions!
        assertFalse(MobilityMath.shouldJumpForStep(64, 64, 63.50D, true, false, false, false, false, false, 0.4D),
                "Walking across bottom slabs (feetY=63.50, srcY=dstY=64) must NOT jump");
        assertFalse(MobilityMath.shouldJumpForStep(64, 64, 64.00D, true, false, false, false, false, true, 0.2D),
                "Horizontal collision on a flat segment (dstY <= srcY) must NOT bunny-hop against 2-block walls");
        assertTrue(MobilityMath.shouldJumpForStep(64, 65, 64.00D, true, false, false, false, false, false, 0.8D),
                "Genuine 1-block ascent without step-assist must jump cleanly");
    }

    @Test
    void aStarSurvivesChunkEdgeCorridorReturnsEmptyOnSealedRoomAndUsesBijectivePacking() {
        // 1. Narrow corridor hugging unloaded chunk boundary z = -1 for 35 blocks (> 140 unloaded neighbor probes >> old 50 cap!)
        ConfigurableGridWorld edgeWorld = new ConfigurableGridWorld(63).withLoadedBounds(-4, 48, 0, 16);
        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 edgeGoal = new BlockPos3(35, 64, 0);
        Optional<PathResult> edgeOpt = new AStarPathFinder(start, Goals.block(edgeGoal), edgeWorld).calculate(1000, 2000);
        assertTrue(edgeOpt.isPresent() && edgeOpt.get().reachedGoal,
                "A* must not abort after 50 unloaded chunk boundary checks along a loaded corridor");
        assertEquals(edgeGoal, edgeOpt.get().dest());

        // 2. Completely walled-off room inside loaded chunks -> openSet exhausted && !touchedUnloadedChunk -> Optional.empty()!
        ConfigurableGridWorld sealedWorld = new ConfigurableGridWorld(63);
        sealedWorld.fill(-3, 64, -3, 3, 67, -3, Cell.SOLID);
        sealedWorld.fill(-3, 64, 3, 3, 67, 3, Cell.SOLID);
        sealedWorld.fill(-3, 64, -3, -3, 67, 3, Cell.SOLID);
        sealedWorld.fill(3, 64, -3, 3, 67, 3, Cell.SOLID);
        Optional<PathResult> sealedOpt = new AStarPathFinder(
                new BlockPos3(0, 64, 0), Goals.block(new BlockPos3(15, 64, 0)), sealedWorld).calculate(1000, 2000);
        assertFalse(sealedOpt.isPresent(),
                "Exhausted unreachable graph inside loaded chunks must return Optional.empty(), never a dead-end partial path");

        // 3. Target beyond unloaded chunk boundary -> touchedUnloadedChunk == true -> returns partial advance segment!
        Optional<PathResult> crossChunkOpt = new AStarPathFinder(
                start, Goals.block(new BlockPos3(80, 64, 0)), edgeWorld).calculate(1000, 2000);
        assertTrue(crossChunkOpt.isPresent(), "Target beyond loaded chunk edge should still emit a partial advance segment");
        assertFalse(crossChunkOpt.get().reachedGoal);
        assertTrue(crossChunkOpt.get().dest().x >= 40);

        // 4. Bijective 64-bit coordinate packing has zero collisions across extreme positive/negative coordinates
        int[] sampleXZ = {0, 1, -1, 15, -16, 1024, -1024, 29_999_984, -29_999_984};
        int[] sampleY = {0, 1, 63, 64, 128, 255};
        Set<Long> packed = new HashSet<>();
        int expectedCount = 0;
        for (int x : sampleXZ) {
            for (int z : sampleXZ) {
                for (int y : sampleY) {
                    packed.add(AStarPathFinder.packNodeKey(x, y, z));
                    expectedCount++;
                }
            }
        }
        assertEquals(expectedCount, packed.size(), "packNodeKey must be 100% bijective with zero collisions");
    }

    @Test
    void goalsEqualityIdempotenceAndSharedSweetSpotCompositeVantageSelection() {
        // 1. Goal equals/hashCode & BaritoneEngine idempotent goal deduplication
        BlockPos3 p1 = new BlockPos3(10, 64, 10);
        BlockPos3 p2 = new BlockPos3(11, 64, 10);
        Goal compA = Goals.composite(Arrays.asList(Goals.block(p1), Goals.block(p2)));
        Goal compB = Goals.composite(Arrays.asList(Goals.block(new BlockPos3(10, 64, 10)), Goals.block(new BlockPos3(11, 64, 10))));
        Goal compDiff = Goals.composite(Collections.singletonList(Goals.block(p1)));

        assertEquals(compA, compB);
        assertEquals(compA.hashCode(), compB.hashCode());
        assertNotEquals(compA, compDiff);
        assertEquals(Goals.near(p1, 3), Goals.near(10, 64, 10, 3));
        assertEquals(Goals.getToBlock(p1), Goals.getToBlock(new BlockPos3(10, 64, 10)));
        assertEquals(Goals.xz(10, 10), Goals.xz(10, 10));

        assertTrue(Goals.shouldKeepActiveSearch(compA, false, false, true, compB, false, false));
        assertFalse(Goals.shouldKeepActiveSearch(compA, false, false, false, compB, false, false));
        assertFalse(Goals.shouldKeepActiveSearch(compA, false, false, true, compB, true, false));
        assertFalse(Goals.shouldKeepActiveSearch(compA, false, false, true, compDiff, false, false));

        // 2. Shared sweet-spot vantage scoring for sequential multi-chest / multi-hatch interaction
        BlockPos3 chestA = new BlockPos3(10, 64, 10);
        BlockPos3 chestB = new BlockPos3(12, 64, 10); // 2 blocks East of Chest A
        BlockPos3 playerFeet = new BlockPos3(6, 64, 10);

        BlockPos3 westOnly = new BlockPos3(9, 64, 10);     // Closer to player, CANNOT reach Chest B
        BlockPos3 sweetSpot = new BlockPos3(11, 64, 11);   // Unobstructed shared LOS to BOTH Chest A and Chest B!
        BlockPos3 perchedTop = new BlockPos3(10, 65, 10);  // Standing directly on top of Chest A

        double scoreWest = MobilityMath.scoreVantageCandidate(westOnly, chestA, playerFeet, 3, 0, 0, false, chestB, false);
        double scoreSweet = MobilityMath.scoreVantageCandidate(sweetSpot, chestA, playerFeet, 3, 0, 0, false, chestB, true);
        double scorePerched = MobilityMath.scoreVantageCandidate(perchedTop, chestA, playerFeet, 0, 0, 0, false, chestB, true);

        assertTrue(scoreSweet < scoreWest - 18.0D, "Shared-LOS sweet spot must decisively beat single-target side");
        assertTrue(scorePerched > scoreWest + 50.0D, "Perched top-of-target must remain heavily penalized");

        List<BlockPos3> sortedCands = Arrays.asList(sweetSpot, westOnly, perchedTop);
        List<Double> sortedScores = Arrays.asList(scoreSweet, scoreWest, scorePerched);
        List<BlockPos3> primaryVantages = MobilityMath.selectPrimaryCompositeVantages(sortedCands, sortedScores, 8);
        assertEquals(Collections.singletonList(sweetSpot), primaryVantages,
                "Attempt #1 composite goals must lock onto shared-LOS sweet spot and exclude non-shared / perched tiles");

        // 3. First-try composite LOS goal arrives on unobstructed side instead of stopping behind a 1-thick wall!
        ConfigurableGridWorld pipedFactory = new ConfigurableGridWorld(63);
        BlockPos3 machine = new BlockPos3(6, 64, 0);
        pipedFactory.set(machine.x, machine.y, machine.z, Cell.SOLID);
        // Solid wall blocking West, North, South faces at x=5 / z=+-1, leaving ONLY East face (7, 64, 0) unobstructed!
        pipedFactory.fill(5, 64, -1, 5, 66, 1, Cell.SOLID);
        pipedFactory.fill(6, 64, -1, 6, 66, -1, Cell.SOLID);
        pipedFactory.fill(6, 64, 1, 6, 66, 1, Cell.SOLID);

        Goal unobstructedLosGoal = Goals.composite(Collections.singletonList(Goals.block(new BlockPos3(7, 64, 0))));
        Optional<PathResult> firstTry = new AStarPathFinder(
                new BlockPos3(0, 64, 0), unobstructedLosGoal, pipedFactory).calculate(1000, 2000);
        assertTrue(firstTry.isPresent() && firstTry.get().reachedGoal);
        assertEquals(new BlockPos3(7, 64, 0), firstTry.get().dest(),
                "Composite LOS goal routes A* around the wall to the unobstructed East face on Attempt #1");

        // 4. Early-cancel walk margin prevents high-speed overshoot at 4.45m while allowing safe 4.10m cancel
        assertFalse(MobilityMath.canEarlyCancelWalkForOpen(4.45D * 4.45D, 4.50D, 0.65D));
        assertTrue(MobilityMath.canEarlyCancelWalkForOpen(4.10D * 4.10D, 4.50D, 0.65D));
        assertTrue(MobilityMath.canEarlyCancelWalkForOpen(4.35D * 4.35D, 4.50D, 0.04D));
    }
}
