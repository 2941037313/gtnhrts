package com.gtnhrts.baritone;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.ActionCosts;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.PathResult;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests verifying the Baritone 1.7.10 A* pathfinder across flat floors,
 * walls, stairs, safe drops, lava hazards, diagonal corner blocks, ladders, and station adjacency.
 */
class AStarPathFinderTest {
    private enum Cell {
        AIR, SOLID, WATER, LAVA, LADDER
    }

    private static class MockWorld implements IWorldView {
        private final Map<BlockPos3, Cell> blocks = new HashMap<>();
        private final int defaultFloorY;

        MockWorld(int defaultFloorY) {
            this.defaultFloorY = defaultFloorY;
        }

        void set(int x, int y, int z, Cell cell) {
            blocks.put(new BlockPos3(x, y, z), cell);
        }

        void fill(int x0, int y0, int z0, int x1, int y1, int z1, Cell cell) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        set(x, y, z, cell);
                    }
                }
            }
        }

        Cell get(int x, int y, int z) {
            Cell c = blocks.get(new BlockPos3(x, y, z));
            if (c != null) return c;
            return y <= defaultFloorY ? Cell.SOLID : Cell.AIR;
        }

        @Override
        public boolean isLoaded(int x, int z) {
            return Math.abs(x) <= 64 && Math.abs(z) <= 64;
        }

        @Override
        public boolean canWalkOn(int x, int y, int z) {
            Cell c = get(x, y, z);
            return c == Cell.SOLID || c == Cell.LADDER;
        }

        @Override
        public boolean canWalkThrough(int x, int y, int z) {
            Cell c = get(x, y, z);
            return c == Cell.AIR || c == Cell.WATER || c == Cell.LADDER;
        }

        @Override
        public boolean isWater(int x, int y, int z) {
            return get(x, y, z) == Cell.WATER;
        }

        @Override
        public boolean isClimbable(int x, int y, int z) {
            return get(x, y, z) == Cell.LADDER;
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
            return 20.0;
        }
    }

    @Test
    void findsFlatPathAcrossOpenFloor() {
        MockWorld world = new MockWorld(63);
        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(10, 64, 4);

        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(dest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        PathResult path = opt.get();
        assertTrue(path.reachedGoal);
        assertEquals(start, path.positions.get(0));
        assertEquals(dest, path.dest());
    }

    @Test
    void detoursAroundSolidWall() {
        MockWorld world = new MockWorld(63);
        // Build a 3-tall wall at x = 3 from z = -3..3
        world.fill(3, 64, -3, 3, 66, 3, Cell.SOLID);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(6, 64, 0);

        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(dest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        PathResult path = opt.get();
        assertTrue(path.reachedGoal);
        assertEquals(dest, path.dest());
        for (BlockPos3 p : path.positions) {
            assertNotEquals(Cell.SOLID, world.get(p.x, p.y, p.z), "Path must never walk through solid wall");
        }
    }

    @Test
    void climbsStairsUpAndDescendsSafely() {
        MockWorld world = new MockWorld(63);
        // 3-step staircase up at x=2 (y=64), x=3 (y=65), x=4 (y=66), landing at x=5 (y=66)
        world.set(2, 64, 0, Cell.SOLID);
        world.fill(3, 64, 0, 3, 65, 0, Cell.SOLID);
        world.fill(4, 64, 0, 5, 66, 0, Cell.SOLID);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 top = new BlockPos3(5, 67, 0);

        Optional<PathResult> upOpt = new AStarPathFinder(start, Goals.block(top), world).calculate(1000, 2000);
        assertTrue(upOpt.isPresent());
        assertTrue(upOpt.get().reachedGoal);
        assertEquals(top, upOpt.get().dest());

        // Safe 3-block drop off the back of x=5 onto x=6, y=64
        BlockPos3 downDest = new BlockPos3(7, 64, 0);
        Optional<PathResult> downOpt = new AStarPathFinder(top, Goals.block(downDest), world).calculate(1000, 2000);
        assertTrue(downOpt.isPresent());
        assertTrue(downOpt.get().reachedGoal);
        assertEquals(downDest, downOpt.get().dest());
    }

    @Test
    void avoidsLavaHazardAndTakesSafeDetour() {
        MockWorld world = new MockWorld(63);
        // Lava trench at x = 3, z = -2..2 with a safe bridge at z = 3
        world.fill(3, 63, -2, 3, 63, 2, Cell.LAVA);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(6, 64, 0);

        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(dest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        PathResult path = opt.get();
        assertTrue(path.reachedGoal);
        for (BlockPos3 p : path.positions) {
            assertNotEquals(Cell.LAVA, world.get(p.x, p.y - 1, p.z), "Path must never step onto lava");
            assertNotEquals(Cell.LAVA, world.get(p.x, p.y, p.z), "Path must never enter lava");
        }
    }

    @Test
    void blocksDiagonalSqueezeBetweenSolidCorners() {
        MockWorld world = new MockWorld(63);
        // Two walls touching diagonally around (0,64,0) -> (1,64,1): solid at (1,64..65,0) and (0,64..65,1)
        world.fill(1, 64, 0, 1, 65, 0, Cell.SOLID);
        world.fill(0, 64, 1, 0, 65, 1, Cell.SOLID);
        // Seal around (1,64,1) so the only way in would be an illegal diagonal squeeze
        world.fill(2, 64, 1, 2, 65, 1, Cell.SOLID);
        world.fill(1, 64, 2, 1, 65, 2, Cell.SOLID);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 trappedDest = new BlockPos3(1, 64, 1);

        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(trappedDest), world).calculate(500, 800);
        if (opt.isPresent()) {
            assertFalse(opt.get().reachedGoal, "Must not squeeze diagonally between two solid corner pillars");
        }
    }

    @Test
    void climbsVerticalLadderShaft() {
        MockWorld world = new MockWorld(63);
        // Upper platform at y = 67 (feet at y = 68), ladder column at (2, 64..67, 0)
        world.fill(3, 67, -1, 5, 67, 1, Cell.SOLID);
        world.fill(2, 64, 0, 2, 67, 0, Cell.LADDER);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 upperDest = new BlockPos3(4, 68, 0);

        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(upperDest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        assertTrue(opt.get().reachedGoal);
        assertEquals(upperDest, opt.get().dest());
    }

    @Test
    void reachesAdjacentStationViaGoalGetToBlock() {
        MockWorld world = new MockWorld(63);
        // Place a solid machine block at (5, 64, 0)
        BlockPos3 machinePos = new BlockPos3(5, 64, 0);
        world.set(machinePos.x, machinePos.y, machinePos.z, Cell.SOLID);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        Goal goal = Goals.getToBlock(machinePos);

        Optional<PathResult> opt = new AStarPathFinder(start, goal, world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        PathResult path = opt.get();
        assertTrue(path.reachedGoal);
        assertTrue(goal.isInGoal(path.dest().x, path.dest().y, path.dest().z));
        assertNotEquals(machinePos, path.dest(), "Should stop adjacent to solid machine, not inside it");
    }

    @Test
    void classifiesCopterPackNanoSuitAdvNanoAndQuantumMobilityAccurately() {
        // 1. Adventure Backpack CopterPack: active ONLY when status != 0, fuel > 0, and not in water
        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState copterOff =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 0, 8000, 0, false, false);
        assertFalse(copterOff.canFly, "CopterPack in OFF_MODE must not claim flight");

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState copterDry =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 2, 0, 0, false, false);
        assertFalse(copterDry.canFly, "CopterPack with 0 fuel must not claim flight");

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState copterHover =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 2, 16000, 0, false, false);
        assertTrue(copterHover.canFly && copterHover.isCopter && copterHover.hoverMode && !copterHover.creativeLike);

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState copterWater =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 2, 16000, 0, true, false);
        assertFalse(copterWater.canFly, "CopterPack disables itself in water");

        // 2. Base IC2 NanoSuit Chestplate does NOT fly, while GraviSuite Advanced NanoChestPlate DOES when engine ON + charged
        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState baseNano =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "ic2.core.item.armor.itemarmornanosuit ic2:itemarmornanochestplate", true,
                        false, false, false, false, 0, 0, 1000000, false, false);
        assertFalse(baseNano.canFly, "Base IC2 NanoSuit Chestplate has no flight");

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState advNanoOff =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "gravisuite.itemadvancednanochestplate gravisuite:advnanochestplate", true,
                        false, true, false, false, 0, 0, 3000000, false, false);
        assertFalse(advNanoOff.canFly, "AdvNanoChestPlate with engine OFF must not claim flight");

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState advNanoOn =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "gravisuite.itemadvancednanochestplate gravisuite:advnanochestplate", true,
                        true, true, false, false, 0, 0, 3000000, false, false);
        assertTrue(advNanoOn.canFly && !advNanoOn.creativeLike && advNanoOn.hoverMode);

        // 3. IC2 QuantumSuit Chestplate jetpack requires both NBT jetpack=true AND EU charge
        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState qOff =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "ic2.core.item.armor.itemarmorquantumsuit ic2:itemarmorquantumchest", true,
                        false, false, false, false, 0, 0, 10000000, false, false);
        assertFalse(qOff.canFly, "QuantumChest with jetpack disabled must not claim flight");

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState qOn =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "ic2.core.item.armor.itemarmorquantumsuit ic2:itemarmorquantumchest", true,
                        false, false, true, true, 0, 0, 10000000, false, false);
        assertTrue(qOn.canFly && !qOn.creativeLike && qOn.hoverMode);

        // 4. EMT Wings are glide/leap only (NOT vertical hover flight!), while AB CoalJetpack & GalaxySpace JetPlate fly
        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState emtWing =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "emt.item.armor.wings.itemquantumwing emt:quantumwing", false,
                        false, false, false, false, 0, 0, 1000000, false, false);
        assertFalse(emtWing.canFly, "EMT Wings are glide-only and must not claim vertical hover flight");

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState coalJetOn =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:coaljetpack itemcoaljetpack", true,
                        false, false, false, false, 1, 8000, 0, false, false);
        assertTrue(coalJetOn.canFly && !coalJetOn.creativeLike && !coalJetOn.isCopter);

        com.gtnhrts.baritone.pathing.MobilityMath.ChestFlightState gsJetPlate =
                com.gtnhrts.baritone.pathing.MobilityMath.classifyFlightDescriptor(
                        "galaxyspace.core.item.armor.itemspacesuitjetplate galaxyspace:item.spacesuit_jetplate", true,
                        false, false, false, false, 0, 0, 50000, false, false);
        assertTrue(gsJetPlate.canFly && !gsJetPlate.creativeLike);
    }

    @Test
    void scalesArrivalRadiusAndGatesCornersForQuantumLeggings() {
        double normalRad = com.gtnhrts.baritone.pathing.MobilityMath.computeArrivalRadius(0.18, false, false);
        double quantumFastRad = com.gtnhrts.baritone.pathing.MobilityMath.computeArrivalRadius(0.75, true, false);
        double quantumFinalRad = com.gtnhrts.baritone.pathing.MobilityMath.computeArrivalRadius(0.75, true, true);
        assertTrue(normalRad < 0.35, "Normal walking keeps tight waypoint radius");
        assertTrue(quantumFastRad >= 0.55 && quantumFastRad <= 0.68,
                "Quantum Leggings intermediate radius expands to prevent high-speed overshoot");
        assertTrue(quantumFinalRad <= 0.36, "Final destination stays tightly aligned");

        // Straight 5-node corridor: Quantum Leggings sprints at index 0..1, slows down before final 3 nodes
        java.util.List<BlockPos3> straight = java.util.Arrays.asList(
                new BlockPos3(0, 64, 0), new BlockPos3(1, 64, 0), new BlockPos3(2, 64, 0),
                new BlockPos3(3, 64, 0), new BlockPos3(4, 64, 0));
        java.util.List<com.gtnhrts.baritone.pathing.MoveType> moves = java.util.Arrays.asList(
                com.gtnhrts.baritone.pathing.MoveType.TRAVERSE_EAST,
                com.gtnhrts.baritone.pathing.MoveType.TRAVERSE_EAST,
                com.gtnhrts.baritone.pathing.MoveType.TRAVERSE_EAST,
                com.gtnhrts.baritone.pathing.MoveType.TRAVERSE_EAST);
        PathResult straightPath = new PathResult(straight, moves, Goals.block(straight.get(4)), true, 5, 1L);
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.shouldSprintSegment(straightPath, 0, true));
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.shouldSprintSegment(straightPath, 1, true));
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.shouldSprintSegment(straightPath, 2, true),
                "Quantum Leggings slows down approaching end of path");

        // Corner at node 2: Quantum Leggings must NOT sprint into the turn
        java.util.List<BlockPos3> corner = java.util.Arrays.asList(
                new BlockPos3(0, 64, 0), new BlockPos3(1, 64, 0), new BlockPos3(2, 64, 0),
                new BlockPos3(2, 64, 1), new BlockPos3(2, 64, 2));
        PathResult cornerPath = new PathResult(corner, moves, Goals.block(corner.get(4)), true, 5, 1L);
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.shouldSprintSegment(cornerPath, 0, true),
                "Quantum Leggings must not super-sprint into an upcoming corner");
    }

    @Test
    void fliesOverTallWallAndAirGapWithFlightProfile() {
        MockWorld world = new MockWorld(63) {
            @Override
            public boolean canFlyOrJetpack() {
                return true;
            }
        };
        // Tall wall from z=-10..10 blocking ground route completely
        world.fill(3, 64, -10, 3, 68, 10, Cell.SOLID);
        // Deep pit behind the wall
        world.fill(4, 60, -2, 5, 63, 2, Cell.AIR);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(7, 64, 0);
        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(dest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        assertTrue(opt.get().reachedGoal);
        assertTrue(opt.get().moves.contains(com.gtnhrts.baritone.pathing.MoveType.FLIGHT_UP),
                "Flight-equipped pathfinder should fly vertically over tall obstacles");
    }
}
