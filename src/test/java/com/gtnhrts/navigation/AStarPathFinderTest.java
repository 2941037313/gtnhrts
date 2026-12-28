package com.gtnhrts.navigation;

import com.gtnhrts.features.mining.automation.OreMiningController;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.ActionCosts;
import com.gtnhrts.navigation.pathing.IWorldView;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.navigation.pathing.MoveType;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 导航系统 1.7.10 A* 寻路器在平地、高墙绕行、台阶攀爬、安全跳落、
 * 岩浆避险、对角线墙角防卡穿、梯子攀爬以及工作站邻接交互场景下的无头 JUnit 5 单元测试。
 */
class AStarPathFinderTest {
    @Test void inspectionDoesNotFollowAPartialPathToASealedRoom() {
        var world = new MockWorld(63) {
            @Override public boolean isLoaded(int x, int z) { return z == 0 && x >= 0 && x <= 16; }
        };
        var start = new BlockPos3(0, 64, 0);
        var chest = new BlockPos3(15, 64, 0);
        var inside = chest.offset(-1, 0, 0);
        var stand = new Goals.VisibleStand(chest, java.util.Set.of(inside));
        world.fill(12, 64, 0, 12, 66, 0, Cell.SOLID);
        PathResult partial = new AStarPathFinder(start, Goals.block(inside), world).calculate(500, 800).orElseThrow();
        assertFalse(partial.reachedGoal);
        assertFalse(new AStarPathFinder(start, stand, world).calculate(500, 800).isPresent());
        world.fill(12, 64, 0, 12, 65, 0, Cell.AIR);
        var reopened = new AStarPathFinder(start, stand, world).calculate(500, 800).orElseThrow();
        assertTrue(reopened.reachedGoal);
        assertEquals(inside, reopened.dest());
    }

    @Test void swimmingCannotClimbThroughACeilingOrPillarOutOfTheSurface() {
        var world = new MockWorld(56);
        world.fill(0, 57, 0, 0, 63, 0, Cell.WATER);
        var move = new MoveType.MoveResult();
        MoveType.SWIM_UP.evaluate(world, 0, 63, 0, move);
        assertEquals(ActionCosts.COST_INF, move.cost);
        MoveType.PILLAR_UP.evaluate(world, 0, 63, 0, move);
        assertEquals(ActionCosts.COST_INF, move.cost);
        for (var ceiling : new Cell[] {Cell.LAVA, Cell.SOLID}) {
            world.set(0, 61, 0, ceiling);
            MoveType.SWIM_UP.evaluate(world, 0, 59, 0, move);
            assertEquals(ActionCosts.COST_INF, move.cost);
            MoveType.SWIM_UP.evaluate(world, 0, 60, 0, move);
            assertEquals(ActionCosts.COST_INF, move.cost);
        }
    }

    @Test void deepWaterRouteRisesToTheSurfaceThenClimbsOntoShore() {
        var world = new MockWorld(63);
        world.fill(-3, 57, -3, 3, 63, 3, Cell.WATER);
        var start = new BlockPos3(0, 57, 0);
        var shore = new BlockPos3(5, 64, 0);
        var route = new AStarPathFinder(start, Goals.block(shore), world)
                .calculate(1000, 2000, Map.of(), true).orElseThrow();
        assertTrue(route.reachedGoal);
        assertEquals(shore, route.dest());
        for (int i = 1; i <= 6; i++) assertEquals(start.up(i), route.positions.get(i));
        assertTrue(route.moves.contains(MoveType.ASCEND_EAST));
    }

    @Test void deepWaterIsCrossableFromShoreWithoutScaffolding() {
        var world = new MockWorld(63) {
            @Override public boolean isLoaded(int x, int z) { return z == 0 && x >= 0 && x <= 6; }
        };
        world.fill(1, 57, 0, 5, 63, 0, Cell.WATER);
        var route = new AStarPathFinder(new BlockPos3(0, 64, 0), Goals.block(new BlockPos3(6, 64, 0)), world)
                .calculate(1000, 2000, Map.of(), true).orElseThrow();
        assertEquals(MoveType.DESCEND_EAST, route.moves.get(0));
        assertEquals(MoveType.ASCEND_EAST, route.moves.get(route.moves.size() - 1));
        assertTrue(route.positions.stream().allMatch(p -> p.y >= 63));
    }

    @Test void surfaceSwimmingDoesNotPulseJumpAsFeetRiseWithinOneBlock() {
        for (double y : new double[]{62.9, 63.1, 63.21, 63.45, 63.6, 63.4}) {
            assertTrue(MobilityMath.shouldJumpForStep(63, 63, y, false, true, false, false, false, false, 1));
        }
    }

    @Test void breedingWalkAvoidsWaterAndJumpButNormalRouteIsUnchanged() {
        var world = new MockWorld(63);
        world.set(1,64,0,Cell.WATER);
        world.set(2,64,0,Cell.SOLID);
        var start = new BlockPos3(0,64,0);
        var path = new AStarPathFinder(start,Goals.block(new BlockPos3(4,64,0)),world,(x,y,z) -> true)
                .calculate(1000,2000).orElseThrow();
        assertTrue(path.reachedGoal);
        assertTrue(path.positions.stream().allMatch(p -> p.y == 64 && !world.isWater(p.x,p.y,p.z)));
        assertTrue(path.positions.stream().anyMatch(p -> p.z != 0));
        var raised = Goals.block(new BlockPos3(2,65,0));
        assertFalse(new AStarPathFinder(start,raised,world,(x,y,z) -> true).calculate(30,75)
                .map(p -> p.reachedGoal).orElse(false));
        assertTrue(new AStarPathFinder(start,raised,world).calculate(1000,2000).orElseThrow().reachedGoal);
    }

    @Test void fieldWalkingDoesNotBlockRoundTripsToAHigherWarehouse() {
        var world = new MockWorld(62);
        // 从 Y=63 的田到 Y=67 的箱子，升降全部发生在田外。
        for (int i=1; i<=4; i++) world.fill(4+i,63,-24,18,62+i,24,Cell.SOLID);
        var field = new BlockPos3(0,63,0);
        var warehouse = new BlockPos3(11,67,0);
        AStarPathFinder.WalkArea area = (x,y,z) -> Math.abs(x)<=1 && Math.abs(z)<=1 && Math.abs(y-63)<=1;
        for (boolean returning : new boolean[]{false,true}) {
            var start = returning ? warehouse : field;
            var dest = returning ? field : warehouse;
            var path = new AStarPathFinder(start,Goals.block(dest),world,area)
                    .calculate(500,1500).orElseThrow();
            assertTrue(path.reachedGoal);
            for (BlockPos3 p : path.positions) if (area.contains(p.x,p.y,p.z)) assertEquals(63,p.y);
        }
    }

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
    void tunnelsThroughSolidRockAndClimbsToTheFaceWithNoPlacing() {
        BlockPos3 start = new BlockPos3(0,40,0);
        BlockPos3 face = new BlockPos3(6,43,0);
        MockWorld rock = new MockWorld(50) {
            @Override public boolean isLoaded(int x, int z) { return x >= 0 && x <= 6 && z == 0; }
            @Override public boolean allowBreak() { return true; }
            @Override public double getBreakCostTicks(int x, int y, int z) {
                return isLoaded(x,z) && y >= start.y && y <= face.y+1 ? 8 : ActionCosts.COST_INF;
            }
        };
        rock.set(0,40,0,Cell.AIR);
        rock.set(0,41,0,Cell.AIR);
        PathResult path = new AStarPathFinder(start, Goals.block(face), rock).calculate(1000,2000).get();
        assertTrue(path.reachedGoal);
        assertTrue(path.moves.contains(MoveType.ASCEND_EAST));
        assertTrue(path.moves.contains(MoveType.TRAVERSE_EAST));
        assertTrue(path.positions.stream().allMatch(pos -> pos.y >= start.y && pos.z == 0));
    }

    @Test
    void traverseFromSidePricesEveryGravelBlockAndRespectsProtectedBlocks() {
        MockWorld gravel = new MockWorld(40) {
            @Override public boolean allowBreak() { return true; }
            @Override public boolean isFallingBlock(int x, int y, int z) {
                return x == 1 && z == 0 && y >= 42 && get(x, y, z) == Cell.SOLID;
            }
            @Override public double getBreakCostTicks(int x, int y, int z) {
                return y == 44 ? ActionCosts.COST_INF : 7;
            }
        };
        gravel.fill(1, 41, 0, 1, 43, 0, Cell.SOLID);
        MoveType.MoveResult step = new MoveType.MoveResult();
        MoveType.TRAVERSE_EAST.evaluate(gravel, 0, 41, 0, step);
        assertEquals(ActionCosts.SPRINT_ONE_BLOCK_COST + 3 * 7, step.cost, 0.001);
        gravel.set(1, 44, 0, Cell.SOLID);
        MoveType.TRAVERSE_EAST.evaluate(gravel, 0, 41, 0, step);
        assertEquals(ActionCosts.COST_INF, step.cost);
    }

    @Test
    void routeToLowerMiningFaceDoesNotClimbTheShaft() {
        MockWorld world = new MockWorld(40);
        world.fill(0, 41, -1, 4, 46, 1, Cell.SOLID);
        world.set(2, 47, 0, Cell.SOLID);
        for (int x = 5; x <= 9; x++) world.fill(x, 41, -1, x, 50 - x, 1, Cell.SOLID);
        OreMiningController.GoalMineOre face =
                new OreMiningController.GoalMineOre(11, 41, 0, true,
                        java.util.Collections.emptySet(), true);
        assertFalse(face.allowsStep(47, 48));
        assertTrue(face.allowsStep(41, 42));
        PathResult path = new AStarPathFinder(new BlockPos3(0, 47, 0), face, world)
                .calculate(1000, 3000).get();
        assertTrue(path.reachedGoal);
        for (int i = 1; i < path.length(); i++) {
            assertTrue(face.allowsStep(path.positions.get(i - 1).y, path.positions.get(i).y));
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
    void replansAroundBlockedApproachButKeepsReverseAndSoleRoute() {
        MockWorld world = new MockWorld(63);
        BlockPos3 from = new BlockPos3(0, 64, 0);
        BlockPos3 to = from.offset(1, 0, 0);
        PathRecovery recovery = new PathRecovery();
        recovery.rememberBlockedStep(from, to, 1);
        Map<Long, Map<Long, Double>> costs = recovery.snapshot(2);

        PathResult detour = new AStarPathFinder(from, Goals.block(to), world).calculate(1000, 2000, costs).get();
        assertTrue(detour.reachedGoal);
        assertNotEquals(to, detour.positions.get(1));
        PathResult reverse = new AStarPathFinder(to, Goals.block(from), world).calculate(1000, 2000, costs).get();
        assertEquals(2, reverse.length());

        world.fill(-1, 64, -1, 2, 66, 1, Cell.SOLID);
        world.fill(0, 64, 0, 1, 65, 0, Cell.AIR);
        PathResult onlyRoute = new AStarPathFinder(from, Goals.block(to), world).calculate(1000, 2000, costs).get();
        assertEquals(to, onlyRoute.positions.get(1));
        assertTrue(recovery.snapshot(241).isEmpty());
    }

    @Test void slippedStairReplansFromActualFeetThroughTheOtherLanding() {
        var feet = new BlockPos3(6, 66, 90);
        var next = new BlockPos3(7, 68, 90);
        var world = new MockWorld(65) {
            @Override public boolean isLoaded(int x, int z) { return x >= 5 && x <= 8 && z >= 88 && z <= 92; }
        };
        world.fill(7, 66, 89, 7, 66, 91, Cell.SOLID);
        world.set(7, 67, 90, Cell.SOLID);
        var goal = new Goals.VisibleStand(new BlockPos3(8, 68, 90), java.util.Set.of(next));
        var route = new AStarPathFinder(feet, goal, world).calculate(500, 800).orElseThrow();
        var from = route.positions.get(route.length() - 2);
        assertEquals(67, from.y);
        var recovery = new PathRecovery();
        recovery.rememberFailedWalk(feet, from, next, 10);
        var costs = recovery.snapshot(11);
        long target = AStarPathFinder.packNodeKey(7, 68, 90);
        assertTrue(costs.get(AStarPathFinder.packNodeKey(6, 66, 90)).containsKey(target));
        assertEquals(Double.POSITIVE_INFINITY, costs.get(AStarPathFinder.packNodeKey(from.x, from.y, from.z)).get(target));
        var retry = new AStarPathFinder(feet, goal, world).calculate(500, 800, costs).orElseThrow();
        assertEquals(next, retry.dest());
        assertNotEquals(from, retry.positions.get(retry.length() - 2));
        for (int i = 1; i < retry.length(); i++)
            assertTrue(retry.positions.get(i).y <= retry.positions.get(i - 1).y + 1);
    }

    @Test void aSecondWalkingFailureTemporarilyClosesEvenTheOnlyForwardEdge() {
        var world = new MockWorld(63) {
            @Override public boolean isLoaded(int x, int z) { return z == 0 && x >= 0 && x <= 16; }
            @Override public boolean isPlainFloor(int x, int y, int z) { return isLoaded(x, z) && y == 64; }
        };
        var start = new BlockPos3(0, 64, 0);
        var end = start.offset(16, 0, 0);
        var from = start.offset(2, 0, 0);
        var to = from.offset(1, 0, 0);
        var recovery = new PathRecovery();
        recovery.rememberFailedWalk(from, from, to, 1);
        assertTrue(new AStarPathFinder(start, Goals.block(end), world)
                .calculate(500, 800, recovery.snapshot(2), true).isPresent());
        recovery.rememberFailedWalk(from, from, to, 3);
        assertTrue(new AStarPathFinder(start, Goals.block(end), world)
                .calculate(500, 800, recovery.snapshot(4), true).isEmpty());
        assertTrue(new AStarPathFinder(end, Goals.block(start), world)
                .calculate(500, 800, recovery.snapshot(4), true).isPresent());
        assertTrue(recovery.snapshot(243).isEmpty());
    }

    @Test
    void resetsRetryBudgetOnlyAfterWalkingAwayFromTheStall() {
        PathRecovery recovery = new PathRecovery();
        BlockPos3 corner = new BlockPos3(10, 64, 10);
        assertFalse(recovery.exhaustedRetries(corner));
        assertFalse(recovery.exhaustedRetries(corner));
        BlockPos3 next = corner.offset(4, 0, 0);
        recovery.reachedWaypoint(next);
        assertFalse(recovery.exhaustedRetries(next));
        recovery.reachedWaypoint(next.offset(1, 0, 1));
        assertFalse(recovery.exhaustedRetries(next));
        assertTrue(recovery.exhaustedRetries(next));
    }

    @Test
    void detoursAroundSolidWall() {
        MockWorld world = new MockWorld(63);
        // 在 x = 3、z = -3..3 处建造一道 3 格高的挡墙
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
        // 沿 x=2 (y=64) -> x=3 (y=65) -> x=4 (y=66) 的三级上行台阶，最终落脚于 x=5 (y=66)
        world.set(2, 64, 0, Cell.SOLID);
        world.fill(3, 64, 0, 3, 65, 0, Cell.SOLID);
        world.fill(4, 64, 0, 5, 66, 0, Cell.SOLID);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 top = new BlockPos3(5, 67, 0);

        Optional<PathResult> upOpt = new AStarPathFinder(start, Goals.block(top), world).calculate(1000, 2000);
        assertTrue(upOpt.isPresent());
        assertTrue(upOpt.get().reachedGoal);
        assertEquals(top, upOpt.get().dest());

        // 从 x=5 高台背面安全跳落 3 格至 x=6, y=64 地面
        BlockPos3 downDest = new BlockPos3(7, 64, 0);
        Optional<PathResult> downOpt = new AStarPathFinder(top, Goals.block(downDest), world).calculate(1000, 2000);
        assertTrue(downOpt.isPresent());
        assertTrue(downOpt.get().reachedGoal);
        assertEquals(downDest, downOpt.get().dest());
    }

    @Test
    void avoidsLavaHazardAndTakesSafeDetour() {
        MockWorld world = new MockWorld(63);
        // 在 x = 3, z = -2..2 挖掘岩浆沟，仅在 z = 3 处留一座安全石桥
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
        // 围绕 (0,64,0) -> (1,64,1) 对角线紧贴的两面实心墙：位于 (1,64..65,0) 与 (0,64..65,1)
        world.fill(1, 64, 0, 1, 65, 0, Cell.SOLID);
        world.fill(0, 64, 1, 0, 65, 1, Cell.SOLID);
        // 封死 (1,64,1) 四周其余通道，使得唯一入口只剩非法的对角线挤墙缝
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
        // 上层平台位于 y = 67（玩家落脚 y = 68），梯子立柱贴在 (2, 64..67, 0)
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
        // 在 (5, 64, 0) 放置一台实心机器方块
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
        // 1. 冒险背包直升机背翼（CopterPack）：仅当 status != 0、燃油 > 0 且不在水中时才启用飞行
        MobilityMath.ChestFlightState copterOff =
                MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 0, 8000, 0, false, false);
        assertFalse(copterOff.canFly, "CopterPack in OFF_MODE must not claim flight");

        MobilityMath.ChestFlightState copterDry =
                MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 2, 0, 0, false, false);
        assertFalse(copterDry.canFly, "CopterPack with 0 fuel must not claim flight");

        MobilityMath.ChestFlightState copterHover =
                MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 2, 16000, 0, false, false);
        assertTrue(copterHover.canFly && copterHover.isCopter && copterHover.hoverMode && !copterHover.creativeLike);

        MobilityMath.ChestFlightState copterWater =
                MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:copterpack itemcopterpack", true,
                        false, false, false, false, 2, 16000, 0, true, false);
        assertFalse(copterWater.canFly, "CopterPack disables itself in water");

        // 2. 基础款 IC2 纳米胸甲不可飞行，而重力装甲附属的高级纳米胸甲在引擎开启且有电时可飞行
        MobilityMath.ChestFlightState baseNano =
                MobilityMath.classifyFlightDescriptor(
                        "ic2.core.item.armor.itemarmornanosuit ic2:itemarmornanochestplate", true,
                        false, false, false, false, 0, 0, 1000000, false, false);
        assertFalse(baseNano.canFly, "Base IC2 NanoSuit Chestplate has no flight");

        MobilityMath.ChestFlightState advNanoOff =
                MobilityMath.classifyFlightDescriptor(
                        "gravisuite.itemadvancednanochestplate gravisuite:advnanochestplate", true,
                        false, true, false, false, 0, 0, 3000000, false, false);
        assertFalse(advNanoOff.canFly, "AdvNanoChestPlate with engine OFF must not claim flight");

        MobilityMath.ChestFlightState advNanoOn =
                MobilityMath.classifyFlightDescriptor(
                        "gravisuite.itemadvancednanochestplate gravisuite:advnanochestplate", true,
                        true, true, false, false, 0, 0, 3000000, false, false);
        assertTrue(advNanoOn.canFly && !advNanoOn.creativeLike && advNanoOn.hoverMode);

        // 3. IC2 量子胸甲喷气背包功能要求 NBT 同时满足 jetpack=true 且存有 EU 电量
        MobilityMath.ChestFlightState qOff =
                MobilityMath.classifyFlightDescriptor(
                        "ic2.core.item.armor.itemarmorquantumsuit ic2:itemarmorquantumchest", true,
                        false, false, false, false, 0, 0, 10000000, false, false);
        assertFalse(qOff.canFly, "QuantumChest with jetpack disabled must not claim flight");

        MobilityMath.ChestFlightState qOn =
                MobilityMath.classifyFlightDescriptor(
                        "ic2.core.item.armor.itemarmorquantumsuit ic2:itemarmorquantumchest", true,
                        false, false, true, true, 0, 0, 10000000, false, false);
        assertTrue(qOn.canFly && !qOn.creativeLike && qOn.hoverMode);

        // 4. 电磁魔法飞翼仅支持滑翔跳跃（不支持垂直悬停飞行！），而冒险背包燃煤喷气背包与星系甲支持飞行
        MobilityMath.ChestFlightState emtWing =
                MobilityMath.classifyFlightDescriptor(
                        "emt.item.armor.wings.itemquantumwing emt:quantumwing", false,
                        false, false, false, false, 0, 0, 1000000, false, false);
        assertFalse(emtWing.canFly, "EMT Wings are glide-only and must not claim vertical hover flight");

        MobilityMath.ChestFlightState coalJetOn =
                MobilityMath.classifyFlightDescriptor(
                        "adventurebackpack:coaljetpack itemcoaljetpack", true,
                        false, false, false, false, 1, 8000, 0, false, false);
        assertTrue(coalJetOn.canFly && !coalJetOn.creativeLike && !coalJetOn.isCopter);

        MobilityMath.ChestFlightState gsJetPlate =
                MobilityMath.classifyFlightDescriptor(
                        "galaxyspace.core.item.armor.itemspacesuitjetplate galaxyspace:item.spacesuit_jetplate", true,
                        false, false, false, false, 0, 0, 50000, false, false);
        assertTrue(gsJetPlate.canFly && !gsJetPlate.creativeLike);
    }

    @Test
    void scalesArrivalRadiusAndGatesCornersForQuantumLeggings() {
        double normalRad = MobilityMath.computeArrivalRadius(0.18, false, false);
        double quantumFastRad = MobilityMath.computeArrivalRadius(0.75, true, false);
        double quantumFinalRad = MobilityMath.computeArrivalRadius(0.75, true, true);
        assertTrue(normalRad < 0.35, "Normal walking keeps tight waypoint radius");
        assertTrue(quantumFastRad >= 0.55 && quantumFastRad <= 0.68,
                "Quantum Leggings intermediate radius expands to prevent high-speed overshoot");
        assertTrue(quantumFinalRad <= 0.36, "Final destination stays tightly aligned");

        // 笔直的 5 节点走廊：穿量子护腿在索引 0..1 开启疾跑，临近末尾 3 个节点前提前减速防冲过头
        java.util.List<BlockPos3> straight = java.util.Arrays.asList(
                new BlockPos3(0, 64, 0), new BlockPos3(1, 64, 0), new BlockPos3(2, 64, 0),
                new BlockPos3(3, 64, 0), new BlockPos3(4, 64, 0));
        java.util.List<MoveType> moves = java.util.Arrays.asList(
                MoveType.TRAVERSE_EAST,
                MoveType.TRAVERSE_EAST,
                MoveType.TRAVERSE_EAST,
                MoveType.TRAVERSE_EAST);
        PathResult straightPath = new PathResult(straight, moves, Goals.block(straight.get(4)), true, 5, 1L);
        assertTrue(MobilityMath.shouldSprintSegment(straightPath, 0, true));
        assertTrue(MobilityMath.shouldSprintSegment(straightPath, 1, true));
        assertFalse(MobilityMath.shouldSprintSegment(straightPath, 2, true),
                "Quantum Leggings slows down approaching end of path");

        // 节点 2 处存在急转弯：穿量子护腿进入弯道前严禁开启高速疾跑
        java.util.List<BlockPos3> corner = java.util.Arrays.asList(
                new BlockPos3(0, 64, 0), new BlockPos3(1, 64, 0), new BlockPos3(2, 64, 0),
                new BlockPos3(2, 64, 1), new BlockPos3(2, 64, 2));
        PathResult cornerPath = new PathResult(corner, moves, Goals.block(corner.get(4)), true, 5, 1L);
        assertFalse(MobilityMath.shouldSprintSegment(cornerPath, 0, true),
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
        // 从 z=-10..10 横贯全场的极高围墙，彻底封死地面绕行路线
        world.fill(3, 64, -10, 3, 68, 10, Cell.SOLID);
        // 围墙背后紧接着一道无底深渊
        world.fill(4, 60, -2, 5, 63, 2, Cell.AIR);

        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(7, 64, 0);
        Optional<PathResult> opt = new AStarPathFinder(start, Goals.block(dest), world).calculate(1000, 2000);
        assertTrue(opt.isPresent());
        assertTrue(opt.get().reachedGoal);
        assertTrue(opt.get().moves.contains(MoveType.FLIGHT_UP),
                "Flight-equipped pathfinder should fly vertically over tall obstacles");
    }
}
