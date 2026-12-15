package com.gtnhrts;

import com.gtnhrts.features.bees.BeeBreedingPlanner;
import com.gtnhrts.features.crops.CropsFarmBuilderPlanner;
import com.gtnhrts.features.crops.CropsFarmZone;
import com.gtnhrts.features.crops.CropsNhPlanner;
import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.features.mining.automation.OreMiningController.GoalMineOre;
import com.gtnhrts.features.mining.automation.OreMiningController.MinerScoringPolicy;
import com.gtnhrts.features.thaumcraft.Tc4ResearchPuzzleSolver;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.BinaryHeapOpenSet;
import com.gtnhrts.navigation.pathing.IWorldView;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.navigation.pathing.PathNode;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 2 轮各子系统与自动挖矿机的纯 Java 无头回归及性能验证套件：
 * <ul>
 *   <li>{@code OreMiningController}：深埋矿石正交/垂直紧邻目标判定、矿袋局部性与同层 Y 切片评分、
 *       破石后废石掉落物过滤；</li>
 *   <li>{@code MiningConfig}：无锁不可变 {@code enabledVeins} volatile 快照读取；</li>
 *   <li>{@code CropsFarmBuilderPlanner} 与 {@code CropsNhPlanner}：由内向外同心顺时针 {@code sortInteriorToRim}、
 *       蛇形（牛耕式）建造步序、基于玩家脚下距离的平局优选、{@code 0.9375} 耕地高度向上取整对齐；</li>
 *   <li>{@code BeeBreedingPlanner}：不可达亲本对 {@code null} 守卫、小数/百分比突变率统一归一化、
 *       蜂后槽已有公主蜂时的纯雄蜂候选池、3x3x3 蜂箱组多方块聚类去重、最近就绪蜂箱挑选；</li>
 *   <li>{@code Tc4ResearchPuzzleSolver}：共享子树合成池扣减耗尽校验、多格稀缺原始要素连桥守卫、
 *       压缩 {@code long} 状态键，以及区分 {@code playerPool} 与 {@code bonusPool} 的合成发包标志位规划；</li>
 *   <li>{@code MobilityMath} 与 {@code BinaryHeapOpenSet}：0 电喷气背包禁飞保护、{@code allowFlying} 奥术悬浮甲门控、
 *       OpenBlocks 电梯最多穿透 4 格实心方块及头顶空间校验，以及 {@code initialCapacity=1} 半交换二叉堆。</li>
 * </ul>
 */
class Round2SubsystemsAndMinerTest {

    // ==================== 1. OreMiningController：深埋矿石紧邻目标判定与局部性评分 ====================

    @Test
    void miningGoalChangesApproachAfterLineOfSightFailure() {
        BlockPos3 ore = new BlockPos3(8, 30, 8);
        BlockPos3 blocked = ore.offset(1, 0, 0);
        BlockPos3 clear = ore.offset(-1, 0, 0);
        java.util.Set<BlockPos3> excluded = new java.util.HashSet<>();
        excluded.add(blocked);
        Goal firstRetry = new GoalMineOre(ore.x, ore.y, ore.z, true, excluded);
        assertFalse(firstRetry.isInGoal(blocked));
        assertTrue(firstRetry.isInGoal(clear));
        excluded.add(clear);
        Goal secondRetry = new GoalMineOre(ore.x, ore.y, ore.z, true, excluded);
        assertTrue(firstRetry.isInGoal(clear));
        assertFalse(secondRetry.isInGoal(clear));
        assertNotEquals(firstRetry, secondRetry);
        assertTrue(secondRetry.isInGoal(ore.offset(0, 0, -1)));
    }

    @Test
    void buriedOreTightGoalNeverStopsBehindStoneWallAndTunnelsAdjacent() {
        BlockPos3 ore = new BlockPos3(5, 30, 0);
        Goal goal = MinerScoringPolicy.createTightMineGoal(ore);
        assertTrue(goal instanceof GoalMineOre);

        // 旧版 GoalNear(2) 会误接受隔着 (4, 30, 0) 石墙站在 (3, 30, 0) 的死胡同位置 -> GoalMineOre 必须拒绝！
        assertFalse(goal.isInGoal(3, 30, 0), "2 blocks away behind a stone wall must NOT satisfy GoalMineOre");
        assertFalse(goal.isInGoal(4, 30, 1), "Diagonal (|dx|+|dz|==2) behind corner stone must NOT satisfy GoalMineOre");
        assertFalse(goal.isInGoal(5, 30, 0), "Standing inside the ore itself must NOT satisfy GoalMineOre");

        // 能够直接露出矿石表面的合法正交四邻及上下垂直站位
        assertTrue(goal.isInGoal(4, 30, 0), "Cardinal west at same Y exposes west face");
        assertTrue(goal.isInGoal(4, 29, 0), "Cardinal west at dy=-1 exposes west face to player head");
        // 地板侧下方的八格都可能完全埋在石头里，此时必须继续向可挖面寻路。
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) assertFalse(goal.isInGoal(ore.x + dx, ore.y + 1, ore.z + dz));
            }
        }
        Goal unsafeBelow = new GoalMineOre(ore.x, ore.y, ore.z, false);
        assertFalse(unsafeBelow.isInGoal(ore.x, ore.y + 1, ore.z));
        assertTrue(unsafeBelow.isInGoal(ore.x - 1, ore.y, ore.z));
        assertTrue(goal.isInGoal(5, 28, 0), "Directly beneath (dy=-2) exposes bottom face above player head");
        assertTrue(goal.isInGoal(5, 31, 0), "Directly above (dy=+1) exposes top face underfoot");

        // 验证开启 allowBreak=true 的 A* 寻路确实会凿穿 x=4 处的实心石墙抵达正交紧邻点！
        IWorldView tunnelWorld = new IWorldView() {
            @Override public boolean isLoaded(int x, int z) { return Math.abs(x) <= 16 && Math.abs(z) <= 16; }
            @Override public boolean canWalkOn(int x, int y, int z) { return y == 29 || (x >= 4 && (y == 30 || y == 31) && z == 0); }
            @Override public boolean canWalkThrough(int x, int y, int z) {
                if (y == 29) return false;
                if (x >= 4 && (y == 30 || y == 31) && Math.abs(z) <= 2) return false; // 布置实心石墙与深埋矿脉方块
                return true;
            }
            @Override public boolean isWater(int x, int y, int z) { return false; }
            @Override public boolean isClimbable(int x, int y, int z) { return false; }
            @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
            @Override public boolean isDangerous(int x, int y, int z) { return false; }
            @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
            @Override public boolean isFarmland(int x, int y, int z) { return false; }
            @Override public double getBreakCostTicks(int x, int y, int z) {
                return (y >= 30 && y <= 31) ? 10.0D : 1_000_000.0D;
            }
            @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
            @Override public boolean allowBreak() { return true; }
            @Override public boolean allowPlace() { return false; }
            @Override public boolean allowSprint() { return true; }
            @Override public int maxFallHeight() { return 3; }
            @Override public double placeBlockPenalty() { return 20.0D; }
        };

        Optional<PathResult> opt = new AStarPathFinder(new BlockPos3(2, 30, 0), goal, tunnelWorld).calculate(1500L, 3000L);
        assertTrue(opt.isPresent() && opt.get().reachedGoal, "A* must tunnel into tight mining goal");
        BlockPos3 end = opt.get().positions.get(opt.get().length() - 1);
        assertTrue(MinerScoringPolicy.isInTightMineGoal(ore.x, ore.y, ore.z, end.x, end.y, end.z),
                "Final tunnel node must stand immediately adjacent to buried ore, got " + end);
    }

    @Test
    void minerLocalityScoringKeepsActivePocketOverDistantExposedCaveOresAndIgnoresFillerDrops() {
        BlockPos3 feet = new BlockPos3(10, 40, 10);
        BlockPos3 lastMined = new BlockPos3(11, 40, 10);

        BlockPos3 pocketBuried = new BlockPos3(12, 40, 10);       // 距玩家 2m、距上个挖掉的矿 1m、处于同一 Y 水平切片的掩埋矿石
        BlockPos3 pocketOffSlice = new BlockPos3(12, 37, 10);     // 位于当前 Y 切片下方 3 层的矿石
        BlockPos3 distantCaveExposed = new BlockPos3(18, 40, 10); // 8m 外洞穴深处暴露在空气中的矿石！

        double scPocket = MinerScoringPolicy.scoreOreCandidate(pocketBuried, feet, lastMined, false);
        double scOffSlice = MinerScoringPolicy.scoreOreCandidate(pocketOffSlice, feet, lastMined, false);
        double scDistantCave = MinerScoringPolicy.scoreOreCandidate(distantCaveExposed, feet, lastMined, true);

        assertTrue(scPocket < scDistantCave,
                "Active <3m pocket ore (" + scPocket + ") must beat 8m distant cave ore (" + scDistantCave + ")");
        assertTrue(scPocket < scOffSlice,
                "Same Y-slice ore (" + scPocket + ") must beat -3Y off-slice ore (" + scOffSlice + ")");

        // 即使 lastMined == null，2.2m 处的近处掩埋矿也优先于 6m 外的裸露洞穴矿，因为裸露加分设有封顶上限！
        double scNearNoHistory = MinerScoringPolicy.scoreOreCandidate(new BlockPos3(12, 40, 11), feet, null, false);
        double scFarExposedNoHistory = MinerScoringPolicy.scoreOreCandidate(new BlockPos3(16, 40, 10), feet, null, true);
        assertTrue(scNearNoHistory < scFarExposedNoHistory,
                "Capped exposed bonus must not let 6m cave ore beat 2.2m nearby pocket ore");

        // 当前活跃矿袋内仍有余矿时，复合矿袋窗口会自动排除远处的零散洞穴矿
        List<BlockPos3> activeTargets = MinerScoringPolicy.selectActivePocketTargets(
                Arrays.asList(pocketBuried, distantCaveExposed),
                Arrays.asList(scPocket, scDistantCave), 16);
        assertEquals(Collections.singletonList(pocketBuried), activeTargets);

        // 挖掘后废石过滤器忽略圆石等掘进废料，但完整保留红石、萤石粉与 GT 粉碎矿石掉落
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:cobblestone"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("tile.stonebrick"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:stone"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:dirt"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:gravel"));
        assertTrue(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:netherrack"));
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:redstone"), "Redstone must NEVER be ignored as 'stone'");
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("minecraft:glowstone_dust"));
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("gregtech:gt.blockores"));
        assertFalse(MinerScoringPolicy.isIgnoredFillerDrop("gregtech:gt.metaitem.01"));

        // 无锁 MiningConfig 快照开关切换验证
        MiningConfig.disableAllVeins();
        assertFalse(MiningConfig.isVeinEspEnabled("ore.mix.diamond"));
        MiningConfig.setVeinEspEnabled("ore.mix.diamond", true);
        assertTrue(MiningConfig.isVeinEspEnabled("ore.mix.diamond"));
        assertTrue(MiningConfig.getEnabledVeinsSnapshot().contains("ore.mix.diamond"));
        MiningConfig.disableAllVeins();
    }

    // ==================== 2. CropsNH：顺时针外圈、蛇形施工步序、就近打破平局与 0.9375 高度对齐 ====================

    @Test
    void concentricClockwiseSortInteriorToRimAndSnakeBuildEliminateCrossFarmSprints() {
        CropsFarmZone zone9 = new CropsFarmZone("z9", "9x9", 0, 0, 8, 8, 65, null);
        int perimeter = 2 * (zone9.widthX() - 1) + 2 * (zone9.lengthZ() - 1); // 外圈共 32 格农田

        // 1. 提取最外圈（32 格）并验证顺时针沿边行走总路程 < 2 倍周长，且全程零 >2m 跨场乱跳！
        List<BlockPos3> outerRim = new ArrayList<>();
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) {
                if (x == 0 || x == 8 || z == 0 || z == 8) {
                    outerRim.add(new BlockPos3(x, 64, z));
                }
            }
        }
        CropsFarmBuilderPlanner.sortInteriorToRim(outerRim, zone9);
        double rimWalkDist = totalPathDistance(outerRim);
        assertTrue(rimWalkDist < perimeter * 2.0D,
                "Outer rim walk distance should be ~1x perimeter (< 2x = " + (perimeter * 2) + "), got " + rimWalkDist);
        assertEquals(0, countLongSprints(outerRim, 2.5D),
                "Concentric clockwise outer rim must walk adjacent tiles with 0 cross-farm sprints!");

        // 2. 完整 9x9 农场建造（铺土 + 锄地 + 插作物架 + 双亲本蛇形交替种植）严格保持由内向外防踩踏顺序，
        //    并彻底消除旧版多达 72 次的横穿农田折返跑！
        CropsFarmBuilderPlanner.BlockInspector emptyStoneWorld = new CropsFarmBuilderPlanner.BlockInspector() {
            @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 65; }
            @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
            @Override public boolean isSolid(int x, int y, int z) { return y < 65; }
            @Override public boolean isWaterSource(int x, int y, int z) { return false; }
            @Override public boolean isDirtOrGrass(int x, int y, int z) { return y == 64 && !(x == 4 && z == 4); }
            @Override public boolean isFarmland(int x, int y, int z) { return false; }
            @Override public boolean isCropStick(int x, int y, int z) { return false; }
            @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
            @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey expectedBlock) { return false; }
        };

        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                zone9, emptyStoneWorld, Arrays.asList("wheat", "reed"));
        List<BlockPos3> hoePositions = new ArrayList<>();
        List<BlockPos3> allStepPositions = new ArrayList<>();
        for (CropsFarmBuilderPlanner.BuildStep s : steps) {
            allStepPositions.add(s.pos);
            if (s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL) {
                hoePositions.add(s.pos);
            }
        }
        assertEquals(80, hoePositions.size());
        // 第 1 个锄地格位于最内圈（围绕中心水坑 edgeDistance == 3），最后 1 个锄地格位于最外圈边缘（edgeDistance == 0）
        BlockPos3 firstHoe = hoePositions.get(0);
        BlockPos3 lastHoe = hoePositions.get(hoePositions.size() - 1);
        assertEquals(3, Math.min(Math.min(firstHoe.x, 8 - firstHoe.x), Math.min(firstHoe.z, 8 - firstHoe.z)));
        assertEquals(0, Math.min(Math.min(lastHoe.x, 8 - lastHoe.x), Math.min(lastHoe.z, 8 - lastHoe.z)));
        assertEquals(0, countLongSprints(hoePositions, 3.5D),
                "All 80 HOE_SOIL steps across 4 concentric rings must have 0 cross-farm sprints (>3.5m)");
        assertTrue(countLongSprints(allStepPositions, 4.5D) <= 4,
                "Full 9x9 farm build must have <= 4 phase-handoff transitions (>4.5m) instead of 72 sprints!");
    }

    @Test
    void cropsNhPlannerTieBreaksByPlayerFeetWithinTierAndSnapsFarmlandSeedDropY() {
        // y=64 处 15/16 格高的耕地使种子袋掉落在 posY = 64.9375 -> 必须向上对齐至可行走空气层 y=65！
        assertEquals(65, CropsNhPlanner.computeSeedDropStandY(64.9375D));
        assertEquals(65, CropsNhPlanner.computeSeedDropStandY(65.0D));
        assertEquals(65, CropsNhPlanner.computeSeedDropStandY(65.125D));

        // 布置 4 个两侧亲本小麦/甘蔗均已成熟的就绪杂交位；玩家站在 (6, 65, 6) 附近
        List<CropsNhPlanner.CropPlotState> plots = Arrays.asList(
                new CropsNhPlanner.CropPlotState(new BlockPos3(0, 65, 0), "wheat", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 65, 1), "reed", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(1, 65, 0), null, 0, 0, 0, false, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(6, 65, 6), "wheat", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(7, 65, 7), "reed", 10, 10, 0, true, false, false),
                new CropsNhPlanner.CropPlotState(new BlockPos3(7, 65, 6), null, 0, 0, 0, false, false, false)
        );
        List<String> parents = Arrays.asList("wheat", "reed");

        // 未传入 playerFeet（null）时：保持旧版列表首项行为 -> 选中 (1, 65, 0)
        CropsNhPlanner.FarmAction legacyAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plots, "stickreed", parents, 21, 31, 0);
        assertEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, legacyAct.type);
        assertEquals(new BlockPos3(1, 65, 0), legacyAct.targetPos);

        // 传入玩家脚下坐标 (7, 65, 5) 时：就近挑选身旁的就绪杂交位 (7, 65, 6)，避免横跨全场跑到 (1, 65, 0)！
        CropsNhPlanner.FarmAction nearAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plots, "stickreed", parents, 21, 31, 0, new BlockPos3(7, 65, 5));
        assertEquals(CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, nearAct.type);
        assertEquals(new BlockPos3(7, 65, 6), nearAct.targetPos);

        // 高优先级的除草动作 REMOVE_WEED (0, 65, 1) 依然严格优先于距离更近的低优先级插双层架动作！
        List<CropsNhPlanner.CropPlotState> plotsWithDistantWeed = new ArrayList<>(plots);
        plotsWithDistantWeed.add(new CropsNhPlanner.CropPlotState(
                new BlockPos3(0, 65, 1), null, 0, 0, 0, false, false, true));
        CropsNhPlanner.FarmAction weedAct = CropsNhPlanner.computeNextAction(
                CropsNhPlanner.Mode.AUTO_MUTATE, plotsWithDistantWeed, "stickreed", parents, 21, 31, 0,
                new BlockPos3(7, 65, 5));
        assertEquals(CropsNhPlanner.ActionType.REMOVE_WEED, weedAct.type);
        assertEquals(new BlockPos3(0, 65, 1), weedAct.targetPos);
    }

    // ==================== 3. BeeBreedingPlanner：不可达守卫、纯雄蜂池与大蜂箱多方块去重 ====================

    @Test
    void beePlannerRejectsUnreachablePairsFiltersLoadedPrincessPoolAndDeduplicatesAlvearies() {
        List<BeeBreedingPlanner.BeeCandidate> inv = Arrays.asList(
                new BeeBreedingPlanner.BeeCandidate(1, true, false, "Forest", "Forest", true, 2),
                new BeeBreedingPlanner.BeeCandidate(2, true, false, "Noble", "Majestic", true, 3),
                new BeeBreedingPlanner.BeeCandidate(3, false, false, "Meadows", "Forest", true, 2),
                new BeeBreedingPlanner.BeeCandidate(4, false, false, "Majestic", "Cultivated", true, 2)
        );

        // 1. 不可达目标蜂种（parentA=null, parentB=null, targetAlleles=0）必须安全返回 null，绝不能胡乱杂交随机蜜蜂！
        assertNull(BeeBreedingPlanner.chooseBestPair(inv, null, null, "Infinity"),
                "Unreachable bee species with 0 target alleles must return null instead of pairing random bees");

        // 2. 0..1 小数制与 0..100 百分制的基础突变率计算出的归一化路径代价完全一致
        List<BeeBreedingPlanner.BeeMutationEdge> fracMuts = Arrays.asList(
                new BeeBreedingPlanner.BeeMutationEdge("Forest", "Meadows", "Common", 0.15F, Collections.emptyList()),
                new BeeBreedingPlanner.BeeMutationEdge("Forest", "Meadows", " CommonSlow", 0.02F, Collections.emptyList())
        );
        assertEquals(15, BeeBreedingPlanner.normalizeChancePercent(0.15F));
        assertEquals(15, BeeBreedingPlanner.normalizeChancePercent(15.0F));
        assertEquals(1, BeeBreedingPlanner.planBreedingPath(
                new HashSet<>(Arrays.asList("Forest", "Meadows")), "Common", fracMuts).size());

        // 3. 当女王槽内已放入森林公主蜂（槽位 1）时，背包里的贵族公主蜂（槽位 2）必须从雄蜂配种候选池中排除！
        BeeBreedingPlanner.BeeCandidate loadedForestP = inv.get(0);
        List<BeeBreedingPlanner.BeeCandidate> droneOnlyPool =
                BeeBreedingPlanner.buildDroneOnlyPoolForLoadedPrincess(loadedForestP, inv);
        assertEquals(3, droneOnlyPool.size(), "Pool must contain loadedPrincess + 2 drones only");
        BeeBreedingPlanner.PairChoice loadedChoice =
                BeeBreedingPlanner.chooseBestPair(droneOnlyPool, "Forest", "Meadows", "Common");
        assertNotNull(loadedChoice);
        assertEquals(1, loadedChoice.princess.slotIndex, "Must pair with the already-loaded princess in queenSlot");
        assertEquals(3, loadedChoice.drone.slotIndex);
        Set<String> owned = BeeBreedingPlanner.collectOwnedSpeciesFromPool(droneOnlyPool);
        assertTrue(owned.contains("Cultivated"), "Recessive secondarySpecies must be included in owned set");

        // 4. 两座 3x3x3 大蜂箱多方块结构（27 + 27 = 54 个 TileAlveary 方块）聚类去重后精确折叠为 2 个外表面交互点！
        List<BlockPos3> alvearyBlocks = new ArrayList<>();
        for (int dx = 0; dx < 3; dx++) {
            for (int dy = 0; dy < 3; dy++) {
                for (int dz = 0; dz < 3; dz++) {
                    alvearyBlocks.add(new BlockPos3(10 + dx, 64 + dy, 20 + dz));
                    alvearyBlocks.add(new BlockPos3(20 + dx, 64 + dy, 20 + dz));
                }
            }
        }
        BlockPos3 feet = new BlockPos3(9, 64, 21);
        List<BlockPos3> deduped = BeeBreedingPlanner.deduplicateAlvearyClusters(alvearyBlocks, feet);
        assertEquals(2, deduped.size(), "54 blocks from two 3x3x3 Alvearies must deduplicate to 2 representatives");
        assertNotEquals(new BlockPos3(11, 65, 21), deduped.get(0), "Buried 3x3x3 center block must never be selected");
        assertNotEquals(new BlockPos3(21, 65, 21), deduped.get(1), "Buried 3x3x3 center block must never be selected");

        // 最近就绪蜂箱选择器自动跳过冷却锁定的蜂箱，挑选距玩家脚下最近的可用蜂箱
        Map<BlockPos3, Long> cooldowns = new HashMap<>();
        cooldowns.put(deduped.get(0), 5000L);
        assertEquals(deduped.get(1), BeeBreedingPlanner.selectNearestReadyApiary(deduped, cooldowns, 3000L, feet));
        assertEquals(deduped.get(0), BeeBreedingPlanner.selectNearestReadyApiary(deduped, cooldowns, 6000L, feet));
    }

    // ==================== 4. TC4 研究解谜器：共享子树要素耗尽、多格稀缺原始要素连桥与桌面奖励池标志 ====================

    @Test
    void tc4SolverPreventsSharedSubtreeAndMultiHexDoubleSpendAndPlansBonusFlags() {
        Tc4ResearchPuzzleSolver.AspectGraph g = new Tc4ResearchPuzzleSolver.AspectGraph();
        for (String p : new String[]{"aer", "terra", "ignis", "aqua", "ordo", "perditio"}) {
            g.addAspect(p, null, null);
        }
        g.addAspect("motus", "aer", "ordo");
        g.addAspect("potentia", "ordo", "ignis");
        g.addAspect("vacuos", "aer", "perditio");
        // 左右两棵合成子树同时依赖 "ordo" 秩序要素的复合要素（当 motus=0 且 potentia=0 时共需消耗 2 点 ordo！）
        g.addAspect("dualordo", "motus", "potentia");

        // 1. 共享子树要素池耗尽校验：仅剩 1 点 "ordo" 时，绝不能虚空透支合成出 dualordo！
        Map<String, Integer> oneOrdoPool = new HashMap<>();
        oneOrdoPool.put("aer", 10);
        oneOrdoPool.put("ignis", 10);
        oneOrdoPool.put("ordo", 1);
        double impossibleCost = Tc4ResearchPuzzleSolver.simulateSynthesisCost("dualordo", g, oneOrdoPool);
        assertTrue(impossibleCost < 0.0D, "dualordo needing 2x ordo across subtrees must fail when ordo==1");
        assertEquals(1, oneOrdoPool.get("ordo").intValue(), "Failed synthesis simulation must leave pool intact");

        // 拥有 2 点 "ordo" 时，dualordo 合成成功，并原子扣减 1 点风、1 点火与 2 点秩序！
        oneOrdoPool.put("ordo", 2);
        double okCost = Tc4ResearchPuzzleSolver.simulateSynthesisCost("dualordo", g, oneOrdoPool);
        assertTrue(okCost > 0.0D);
        assertEquals(0, oneOrdoPool.get("ordo").intValue());
        assertEquals(9, oneOrdoPool.get("aer").intValue());
        assertEquals(9, oneOrdoPool.get("ignis").intValue());

        // 2. 多格六边形连桥：从 (0,0) 的风连向 (4,0) 的风，手头仅有 1 点稀缺秩序与 10 点充裕混沌！
        //    motus->ordo->motus 路径需消耗 3 点秩序（必须在连桥中途被拒绝！），从而自动改走 vacuos->perditio->vacuos 路线！
        Map<Tc4ResearchPuzzleSolver.HexCoord, String> board = new LinkedHashMap<>();
        for (int q = 0; q <= 4; q++) {
            board.put(new Tc4ResearchPuzzleSolver.HexCoord(q, 0), null);
        }
        Tc4ResearchPuzzleSolver.HexCoord rStart = new Tc4ResearchPuzzleSolver.HexCoord(0, 0);
        Tc4ResearchPuzzleSolver.HexCoord rEnd = new Tc4ResearchPuzzleSolver.HexCoord(4, 0);
        board.put(rStart, "aer");
        board.put(rEnd, "aer");
        Set<Tc4ResearchPuzzleSolver.HexCoord> roots = new HashSet<>(Arrays.asList(rStart, rEnd));

        Map<String, Integer> scarceOrdoPool = new HashMap<>();
        scarceOrdoPool.put("aer", 10);
        scarceOrdoPool.put("ordo", 1);      // 稀缺要素：仅剩 1 点！
        scarceOrdoPool.put("perditio", 10); // 充裕要素！

        Tc4ResearchPuzzleSolver.SolveResult res = Tc4ResearchPuzzleSolver.solve(board, roots, g, scarceOrdoPool);
        assertTrue(res.solved, "Solver must avoid double-spending count==1 ordo mid-bridge: " + res.message);
        assertEquals(3, res.placements.size());

        // 3. 发往服务端的要素合成包（PacketAspectCombinationToServer）奖励池标志位（ab1/ab2）精准规划
        Map<String, Integer> playerPool = new HashMap<>();
        playerPool.put("ignis", 2);
        playerPool.put("ordo", 1); // 玩家自身知识池中有 1 点
        Map<String, Integer> bonusPool = new HashMap<>();
        bonusPool.put("aer", 1);   // 仅研究台附加奖励池（bonusAspects）中有！
        bonusPool.put("ordo", 1);  // 研究台附加奖励池中另有 1 点备用！

        List<Tc4ResearchPuzzleSolver.CombineStep> combines = Arrays.asList(
                new Tc4ResearchPuzzleSolver.CombineStep("aer", "ordo", "motus"),      // 风取自桌面奖励池（true），第 1 点秩序取自玩家知识池（false）
                new Tc4ResearchPuzzleSolver.CombineStep("ordo", "ignis", "potentia"), // 第 2 点秩序取自桌面奖励池（true），火取自玩家知识池（false）
                new Tc4ResearchPuzzleSolver.CombineStep("motus", "potentia", "dualordo") // 新合成出的两个中间要素均已进入玩家知识池，最后一步合并均为（false, false）
        );
        List<Tc4ResearchPuzzleSolver.CombinePacketPlan> flags =
                Tc4ResearchPuzzleSolver.planCombinePacketFlags(combines, playerPool, bonusPool);
        assertEquals(3, flags.size());
        assertTrue(flags.get(0).bonusAspect1 && !flags.get(0).bonusAspect2);
        assertTrue(flags.get(1).bonusAspect1 && !flags.get(1).bonusAspect2);
        assertFalse(flags.get(2).bonusAspect1 || flags.get(2).bonusAspect2);
    }

    // ==================== 5. MobilityMath：0 电喷气背包禁飞保护、allowFlying 门控与 OpenBlocks 电梯 ====================

    @Test
    void zeroEuJetpacksAndDisabledHarnessesNeverClaimFlightOrFallImmunity() {
        // 生存模式下刚合成出来无 NBT（0 EU 电量）的电动喷气背包必须返回 canFly == false，严禁高空摔死！
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "gravisuite:gravichestplate", false, true, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-EU !hasNbt GraviChestPlate must not claim flight");
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "galaxyspace:item.spacesuit_jetplate", false, false, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-EU !hasNbt Spacesuit JetPlate must not claim flight");
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "ic2:itemarmorjetpackelectric", false, false, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-EU !hasNbt IC2 Electric Jetpack must not claim flight");
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "simplyjetpacks:jetpacks", true, false, false, false, false, 0, 0, 0.0D, false, false).canFly,
                "0-RF SimplyJetpack must not claim flight");

        // 充有电量的电动喷气背包仍正常启用飞行寻路
        assertTrue(MobilityMath.classifyFlightDescriptor(
                "ic2:itemarmorjetpackelectric", true, false, false, false, true, 0, 0, 15000.0D, false, false).canFly);
        assertTrue(MobilityMath.classifyFlightDescriptor(
                "simplyjetpacks:jetpacks", true, false, true, false, false, 0, 0, 50000.0D, false, false).canFly);

        // 奥术悬浮甲 / 飞翼在提供实时 allowFlying 参数时（12 参数重载）严格受其飞行状态门控
        assertFalse(MobilityMath.classifyFlightDescriptor(
                "thaumcraft:hoverharness", true, false, false, false, false, 0, 0, 0.0D, false, false, false).canFly,
                "Disabled/vis-empty Thaumostatic Harness (allowFlying=false) must not claim flight");
        assertTrue(MobilityMath.classifyFlightDescriptor(
                "thaumcraft:hoverharness", true, false, false, false, false, 0, 0, 0.0D, false, false, true).canFly,
                "Active Thaumostatic Harness (allowFlying=true) grants creative-like flight");
    }

    @Test
    void openBlocksElevatorEnforcesMaxFourSolidBlocksAndHeadspaceClearance() {
        Set<Integer> elevators = new HashSet<>(Arrays.asList(10, 22));
        Set<Integer> solids = new HashSet<>(Arrays.asList(14, 15, 16, 17)); // 上下两部电梯之间恰好隔着 4 格实心方块

        MobilityMath.ElevatorColumnView col4Solids = new MobilityMath.ElevatorColumnView() {
            @Override public boolean isElevator(int y) { return elevators.contains(y); }
            @Override public int getMeta(int y) { return 3; }
            @Override public boolean isPassableHeadspace(int y) { return !solids.contains(y) && !elevators.contains(y); }
            @Override public boolean isSolidObstruction(int y) { return solids.contains(y); }
        };
        assertEquals(22, MobilityMath.findMatchingElevatorY(10, true, col4Solids),
                "<= 4 intervening solid blocks with clear headspace at y=23..24 must teleport to y=22");
        assertEquals(10, MobilityMath.findMatchingElevatorY(22, false, col4Solids),
                "Downward scan across the same 4 solid blocks with clear y=11..12 headspace must teleport to y=10");

        // 插入第 5 格实心阻挡方块后，超出 OpenBlocks 电梯穿透上限，必须阻断电梯传送边！
        solids.add(18);
        assertEquals(-1, MobilityMath.findMatchingElevatorY(10, true, col4Solids),
                "5 intervening solid blocks (> 4 limit) must reject elevator teleportation");

        // 恢复 <= 4 格实心阻挡，但堵住顶层电梯上方玩家头部位置（ty + 2 = 24） -> 必须防窒息拒绝传送！
        solids.remove(18);
        solids.add(24);
        assertEquals(-1, MobilityMath.findMatchingElevatorY(10, true, col4Solids),
                "Blocked headspace at ty + 2 (y=24) must reject elevator destination y=22");
    }

    // ==================== 6. BinaryHeapOpenSet：initialCapacity=1 边界守卫与半交换上下滤 ====================

    @Test
    void binaryHeapOpenSetHandlesTinyInitialCapacityAndHalfSwapDecreaseKeyExactOrder() {
        Goal dummyGoal = Goals.block(new BlockPos3(0, 0, 0));
        BinaryHeapOpenSet heap = new BinaryHeapOpenSet(1); // 旧版在初始容量为 1 时曾存在 capacity < 2 越界隐患，此处专项验证！
        BinaryHeapOpenSet zeroCapHeap = new BinaryHeapOpenSet(0);
        assertTrue(heap.isEmpty() && zeroCapHeap.isEmpty());

        Random rng = new Random(20261204L);
        List<PathNode> nodes = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            PathNode n = new PathNode(i, 64, 0, dummyGoal);
            n.cost = 50.0D + rng.nextDouble() * 500.0D;
            n.combinedCost = n.cost;
            nodes.add(n);
            heap.insert(n);
        }
        assertEquals(200, heap.size());

        // 随机执行 80 次键值减小（decrease-key）更新，充分覆盖半交换上滤（sift-up）逻辑
        for (int k = 0; k < 80; k++) {
            PathNode n = nodes.get(rng.nextInt(nodes.size()));
            n.combinedCost -= rng.nextDouble() * 40.0D;
            heap.update(n);
            assertTrue(n.heapPosition >= 1 && n.heapPosition <= heap.size());
        }

        // 依次弹出全部 200 个节点覆盖半交换下滤（sift-down），并验证出堆序列严格单调非递减
        double prev = Double.NEGATIVE_INFINITY;
        int popped = 0;
        while (!heap.isEmpty()) {
            PathNode min = heap.removeLowest();
            assertEquals(-1, min.heapPosition, "Popped node must reset heapPosition to -1");
            assertTrue(min.combinedCost >= prev,
                    "Heap popped out of order: " + min.combinedCost + " < " + prev);
            prev = min.combinedCost;
            popped++;
        }
        assertEquals(200, popped);
    }

    private static double totalPathDistance(List<BlockPos3> pts) {
        double sum = 0.0D;
        for (int i = 1; i < pts.size(); i++) {
            sum += Math.sqrt(pts.get(i).distSq(pts.get(i - 1)));
        }
        return sum;
    }

    private static int countLongSprints(List<BlockPos3> pts, double thresholdBlocks) {
        double threshSq = thresholdBlocks * thresholdBlocks;
        int sprints = 0;
        for (int i = 1; i < pts.size(); i++) {
            if (pts.get(i).distSq(pts.get(i - 1)) > threshSq) {
                sprints++;
            }
        }
        return sprints;
    }
}
