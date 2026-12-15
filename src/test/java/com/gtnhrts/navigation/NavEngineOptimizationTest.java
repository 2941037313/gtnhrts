package com.gtnhrts.navigation;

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
 * 针对 {@code nav-v2} 新一代导航引擎的纯 Java 无头 JUnit 5 回归与优化测试
 * （与游戏客户端及窗口图形库 100% 解耦）。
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
        // 穿戴量子护腿（速度倍率 2.2 > sqrt(2)）：对角线移动代价必须除以速度因子并优于连走两步正交格！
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
        // 在连续稳定的对角线直道上保持开启疾跑，直到进入终点前的刹车窗口
        assertTrue(MobilityMath.shouldSprintSegment(path, 0, true));
        assertTrue(MobilityMath.shouldSprintSegment(path, 4, true));
        assertFalse(MobilityMath.shouldSprintSegment(path, 6, true), "Must brake within final 3 nodes");

        // 平缓的 45 度八方向折线过渡（东南 -> 东南 -> 东 -> 东 -> 东）必须保持连续疾跑不断档！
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

        // 剧烈的 90 度对角线急折弯（东北 -> 东南）必须强制关闭高速疾跑防甩飞！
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
        // 掏空 y=64 下方的地板形成无支撑悬空区
        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 dest = new BlockPos3(4, 64, 4);
        Optional<PathResult> flyOpt = new AStarPathFinder(start, Goals.block(dest), voidWorld).calculate(1000, 2000);
        assertTrue(flyOpt.isPresent() && flyOpt.get().reachedGoal);
        assertEquals(5, flyOpt.get().length(), "Jetpack/creative flight should fly diagonally across open air");

        // 即使处于飞行状态，(1, 64..65, 0) 处的实心墙角立柱依然必须阻断对角线穿墙角削切
        MoveType.MoveResult res = new MoveType.MoveResult();
        voidWorld.fill(1, 64, 0, 1, 65, 0, Cell.SOLID);
        MoveType.DIAGONAL_SE.evaluate(voidWorld, 0, 64, 0, res);
        assertTrue(res.cost >= ActionCosts.COST_INF, "Diagonal flight must still reject solid side corner pillars");
    }

    @Test
    void bottomSlabFeetSnappingCornerRadiusLookAheadGatingAndNoFlatWallHop() {
        // 1. 踩在下半砖上（feetY = 63.50）时，起点节点向上对齐至空气层 y=64，绝不卡进 y=63 实心半砖内部！
        assertEquals(64, MobilityMath.computeFeetBlockY(63.50D, true));
        assertEquals(64, MobilityMath.computeFeetBlockY(63.875D, true));  // 灵魂沙 / 箱子顶面高度对齐校验
        assertEquals(64, MobilityMath.computeFeetBlockY(64.0625D, true)); // 地毯顶面高度对齐校验
        assertEquals(64, MobilityMath.computeFeetBlockY(64.52D, false));  // 半空跳跃腾空状态不得过早向上取整误判为已登顶

        // 2. 步进高度容差匹配兼容贴地半砖落脚点（|63.50 - 64| = 0.50 <= 0.56）
        assertTrue(MobilityMath.isYMatchedForStep(63.50D, 64, 64));
        assertFalse(MobilityMath.isYMatchedForStep(63.50D, 63, 64));
        assertFalse(MobilityMath.isYMatchedForStep(63.50D, 64, 63));
        ConfigurableGridWorld slabWorld = new ConfigurableGridWorld(63) {
            @Override public boolean isBottomSlab(int x, int y, int z) { return x == 0 && y == 63; }
        };
        slabWorld.set(1, 64, 0, Cell.SOLID);
        MoveType.MoveResult result = new MoveType.MoveResult();
        MoveType.ASCEND_EAST.evaluate(slabWorld, 0, 64, 0, result);
        assertEquals(ActionCosts.COST_INF, result.cost);

        assertFalse(MobilityMath.needsGroundJump(0.50, 0.5, false, true, 0.25));
        assertFalse(MobilityMath.needsGroundJump(1.00, 0.5, true, false, 0.25));
        assertTrue(MobilityMath.needsGroundJump(1.00, 0.5, true, true, 0.25));
        assertTrue(MobilityMath.needsGroundJump(1.00, 0.5, false, false, 0.25));
        assertFalse(MobilityMath.needsGroundJump(1.00, 1.0, false, true, 0.25));
        assertFalse(MobilityMath.isYMatchedForStep(63.00D, 63, 64));

        // 3. 90 度拐角处收紧至 <= 0.24m 的精准到点半径并禁用跨角前瞻跳点
        List<BlockPos3> pillarTurn = Arrays.asList(
                new BlockPos3(0, 64, 1),
                new BlockPos3(0, 64, 0), // 绕过 (1,64,1) 立柱的 90 度拐角顶点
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

        // 4. 跳跃守卫：踩下半砖或平地撞上 2 格高墙时严禁原地乱跳（无兔跳抽搐）！
        assertFalse(MobilityMath.shouldJumpForStep(64, 64, 63.50D, true, false, false, false, false, false, 0.4D),
                "Walking across bottom slabs (feetY=63.50, srcY=dstY=64) must NOT jump");
        assertFalse(MobilityMath.shouldJumpForStep(64, 64, 64.00D, true, false, false, false, false, true, 0.2D),
                "Horizontal collision on a flat segment (dstY <= srcY) must NOT bunny-hop against 2-block walls");
        assertTrue(MobilityMath.shouldJumpForStep(64, 65, 64.00D, true, false, false, false, false, false, 0.8D),
                "Genuine 1-block ascent without step-assist must jump cleanly");
    }

    @Test
    void aStarSurvivesChunkEdgeCorridorReturnsEmptyOnSealedRoomAndUsesBijectivePacking() {
        // 1. 紧贴未加载区块边界 z = -1 延伸 35 格的狭窄走廊（触发超过 140 次未加载邻居探测 >> 旧版 50 次上限！）
        ConfigurableGridWorld edgeWorld = new ConfigurableGridWorld(63).withLoadedBounds(-4, 48, 0, 16);
        BlockPos3 start = new BlockPos3(0, 64, 0);
        BlockPos3 edgeGoal = new BlockPos3(35, 64, 0);
        Optional<PathResult> edgeOpt = new AStarPathFinder(start, Goals.block(edgeGoal), edgeWorld).calculate(1000, 2000);
        assertTrue(edgeOpt.isPresent() && edgeOpt.get().reachedGoal,
                "A* must not abort after 50 unloaded chunk boundary checks along a loaded corridor");
        assertEquals(edgeGoal, edgeOpt.get().dest());

        // 2. 已加载区块内四面封死的密室 -> 开放集耗尽且未触碰未加载区块边界 -> 立即返回 Optional.empty() 宣告不可达！
        ConfigurableGridWorld sealedWorld = new ConfigurableGridWorld(63);
        sealedWorld.fill(-3, 64, -3, 3, 67, -3, Cell.SOLID);
        sealedWorld.fill(-3, 64, 3, 3, 67, 3, Cell.SOLID);
        sealedWorld.fill(-3, 64, -3, -3, 67, 3, Cell.SOLID);
        sealedWorld.fill(3, 64, -3, 3, 67, 3, Cell.SOLID);
        Optional<PathResult> sealedOpt = new AStarPathFinder(
                new BlockPos3(0, 64, 0), Goals.block(new BlockPos3(15, 64, 0)), sealedWorld).calculate(1000, 2000);
        assertFalse(sealedOpt.isPresent(),
                "Exhausted unreachable graph inside loaded chunks must return Optional.empty(), never a dead-end partial path");

        // 3. 终点位于未加载区块边界之外 -> touchedUnloadedChunk == true -> 返回朝终点推进的分段先导路径！
        Optional<PathResult> crossChunkOpt = new AStarPathFinder(
                start, Goals.block(new BlockPos3(80, 64, 0)), edgeWorld).calculate(1000, 2000);
        assertTrue(crossChunkOpt.isPresent(), "Target beyond loaded chunk edge should still emit a partial advance segment");
        assertFalse(crossChunkOpt.get().reachedGoal);
        assertTrue(crossChunkOpt.get().dest().x >= 40);

        // 4. 双射 64 位三维坐标压缩编码在极端正负边界坐标下保持零哈希碰撞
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
        // 1. Goal 的 equals/hashCode 一致性与 NavigationEngine 同目标幂等去重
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

        // 2. 连续访问多个相邻箱子 / 仓口时的共享黄金站位（Sweet-Spot）评分优选
        BlockPos3 chestA = new BlockPos3(10, 64, 10);
        BlockPos3 chestB = new BlockPos3(12, 64, 10); // 站在箱子 A 东侧 2 格处
        BlockPos3 playerFeet = new BlockPos3(6, 64, 10);

        BlockPos3 westOnly = new BlockPos3(9, 64, 10);     // 虽离玩家当前位置更近，但够不着下一站的箱子 B
        BlockPos3 sweetSpot = new BlockPos3(11, 64, 11);   // 同时对箱子 A 与箱子 B 均保持无遮挡视线与触及距离的共享黄金站位！
        BlockPos3 perchedTop = new BlockPos3(10, 65, 10);  // 直接踩在箱子 A 顶面正上方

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

        // 3. 首轮复合视线（LOS）目标一步到位停在无遮挡交互面，杜绝隔着 1 格薄墙停下发呆！
        ConfigurableGridWorld pipedFactory = new ConfigurableGridWorld(63);
        BlockPos3 machine = new BlockPos3(6, 64, 0);
        pipedFactory.set(machine.x, machine.y, machine.z, Cell.SOLID);
        // 用实心墙封死西、北、南三面，仅留东侧 (7, 64, 0) 作为唯一无遮挡交互面！
        pipedFactory.fill(5, 64, -1, 5, 66, 1, Cell.SOLID);
        pipedFactory.fill(6, 64, -1, 6, 66, -1, Cell.SOLID);
        pipedFactory.fill(6, 64, 1, 6, 66, 1, Cell.SOLID);

        Goal unobstructedLosGoal = Goals.composite(Collections.singletonList(Goals.block(new BlockPos3(7, 64, 0))));
        Optional<PathResult> firstTry = new AStarPathFinder(
                new BlockPos3(0, 64, 0), unobstructedLosGoal, pipedFactory).calculate(1000, 2000);
        assertTrue(firstTry.isPresent() && firstTry.get().reachedGoal);
        assertEquals(new BlockPos3(7, 64, 0), firstTry.get().dest(),
                "Composite LOS goal routes A* around the wall to the unobstructed East face on Attempt #1");

        // 4. 提前停步安全裕量：在 4.45m 边缘防止高速冲过头，进入稳妥的 4.10m 范围内才提前结束行走
        assertFalse(MobilityMath.canEarlyCancelWalkForOpen(4.45D * 4.45D, 4.50D, 0.65D));
        assertTrue(MobilityMath.canEarlyCancelWalkForOpen(4.10D * 4.10D, 4.50D, 0.65D));
        assertTrue(MobilityMath.canEarlyCancelWalkForOpen(4.35D * 4.35D, 4.50D, 0.04D));
    }
}
