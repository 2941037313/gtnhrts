package com.gtnhrts;

import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.building.projection.MultiblockStructureExtractor;
import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.actions.BlockPlaceAction;
import com.gtnhrts.production.execution.actions.MineBlockAction;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 热路径零分配物品/原料匹配、带哨兵缓存的反射句柄、首 tick 零寻路多方块原地放置与拆除、
 * 以及每帧零分配 3D 投影渲染的纯 Java 无头 JUnit 5 验证测试套件。
 *
 * <p>严格零 Minecraft 或 LWJGL 类导入与运行时类加载依赖。</p>
 */
class CodePerfAndProjectionOptTest {

    @Test void demolitionCanSkipAnObstructedTopAndRevisitItLater() {
        var feet = new BlockPos3(-3569, 74, -2609);
        var top = new DemolitionManager.DemolitionTarget(new BlockPos3(-3572, 78, -2611), "roof");
        var low = new DemolitionManager.DemolitionTarget(new BlockPos3(-3572, 77, -2611), "support");
        var exposed = new DemolitionManager.DemolitionTarget(new BlockPos3(-3571, 77, -2612), "wall");
        var area = List.of(top, low, exposed);
        assertSame(exposed, DemolitionManager.preferVisible(area, 0, feet, p -> !p.equals(top.pos)));
        assertSame(top, DemolitionManager.preferVisible(area, 0, feet, p -> true));
        top.recordFailure("obstructed", 12000);
        assertSame(exposed, DemolitionManager.preferVisible(area, 0, feet, exposed.pos::equals));
    }

    // =========================================================================
    //  1. 热路径零分配缓存（ItemKey、IngredientSpec、MatchLogic）
    // =========================================================================

    @Test
    void itemKeyPrecomputesHashCanonicalKeyAndFluidMetadataWithFastFailEquals() {
        Set<String> mutableTags = new LinkedHashSet<>(Arrays.asList("plateBronze", "plateAnyBronze"));
        ItemKey solidA = new ItemKey("gregtech:gt.metaitem.01", 17300, "Bronze Plate", mutableTags);
        ItemKey solidB = ItemKey.of("gregtech:gt.metaitem.01", 17300, "青铜板");
        ItemKey solidDiffMeta = ItemKey.of("gregtech:gt.metaitem.01", 11035, "Copper Ingot");
        ItemKey wildcardGt = ItemKey.of("gregtech:gt.metaitem.01", ItemKey.WILDCARD_META, "Any GT MetaItem");

        // 修改调用方传入的原集合绝不能污染 ItemKey.oreTags 内部状态
        mutableTags.add("ingotIron");
        assertFalse(solidA.hasOreTag("ingotIron"));
        assertTrue(solidA.hasOreTag("plateBronze"));

        // 预计算的 canonicalKey 在多次重复调用时必须返回同一个缓存字符串实例
        assertEquals("gregtech:gt.metaitem.01@17300", solidA.canonicalKey());
        assertSame(solidA.canonicalKey(), solidA.canonicalKey());

        // 预计算的 hashCode 与 equals 忽略 displayName/oreTags，并在哈希不匹配时快速短路返回
        assertEquals(solidA.hashCode(), solidB.hashCode());
        assertEquals(solidA, solidB);
        assertNotEquals(solidA, solidDiffMeta);
        assertFalse(solidA.isFluid());
        assertFalse(solidA.isSmelteryFluid());
        assertNull(solidA.getFluidName());
        assertNull(solidA.getSmelteryFluidName());

        // 通配符与精确匹配验证
        assertTrue(solidA.matches(solidB));
        assertTrue(solidA.matches(wildcardGt));
        assertTrue(wildcardGt.matches(solidA));
        assertFalse(solidA.matches(solidDiffMeta));

        // 流体与匠魂冶炼炉流体的预计算类型标记及子串缓存
        ItemKey steam = ItemKey.fluid("Steam", "Steam");
        assertTrue(steam.isFluid());
        assertFalse(steam.isSmelteryFluid());
        assertEquals("steam", steam.getFluidName());
        assertSame(steam.getFluidName(), steam.getFluidName());
        assertNull(steam.getSmelteryFluidName());
        assertEquals("fluid:steam@0", steam.canonicalKey());

        ItemKey moltenBronze = ItemKey.smelteryFluid("Bronze.Molten", "Molten Bronze");
        assertFalse(moltenBronze.isFluid());
        assertTrue(moltenBronze.isSmelteryFluid());
        assertEquals("bronze.molten", moltenBronze.getSmelteryFluidName());
        assertSame(moltenBronze.getSmelteryFluidName(), moltenBronze.getSmelteryFluidName());
        assertNull(moltenBronze.getFluidName());
        assertEquals("ticfluid:bronze.molten@0", moltenBronze.canonicalKey());
    }

    @Test
    void ingredientSpecIndexes512AlternativesInO1WithExactAndWildcardParity() {
        ItemKey singleKey = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        IngredientSpec smallSpec = IngredientSpec.consumed(singleKey, 4);
        assertFalse(smallSpec.isIndexedLookup(), "Specs with < 4 alternatives should avoid HashSet overhead");
        assertTrue(smallSpec.accepts(singleKey));
        assertFalse(smallSpec.accepts(ItemKey.of("minecraft:stone", 0)));

        // 构造包含 512 个矿辞/凿子/GT 候选变体（含通配符原木条目）的大型 IngredientSpec
        List<ItemKey> alts = new ArrayList<>(512);
        for (int i = 0; i < 510; i++) {
            alts.add(ItemKey.of("chisel:marble_pillar", i, "Marble Variant #" + i));
        }
        alts.add(ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Any Oak/Birch Log"));
        alts.add(ItemKey.fluid("water", "Water"));

        IngredientSpec largeSpec = IngredientSpec.consumedAny(alts, 2, "512-Way Building Block");
        assertTrue(largeSpec.isIndexedLookup(), "Specs with >= 4 alternatives must build O(1) lookup index");

        // 每个精确候选变体均可 O(1) 命中匹配
        for (int i = 0; i < 510; i++) {
            assertTrue(largeSpec.accepts(ItemKey.of("chisel:marble_pillar", i)),
                    "Must accept indexed alternative at meta=" + i);
        }
        // 同一注册名下未列出的附加值（meta）必须被拒绝
        assertFalse(largeSpec.accepts(ItemKey.of("chisel:marble_pillar", 999)));
        // 通配符待测物品匹配具体候选注册名时必须放行（与 ItemKey.matches 语义一致）
        assertTrue(largeSpec.accepts(ItemKey.of("chisel:marble_pillar", ItemKey.WILDCARD_META)));
        // 具体子 meta 待测物品匹配通配符候选项时必须放行
        assertTrue(largeSpec.accepts(ItemKey.of("minecraft:log", 2)));
        // 流体及完全无关的注册名校验
        assertTrue(largeSpec.accepts(ItemKey.fluid("water")));
        assertFalse(largeSpec.accepts(ItemKey.fluid("lava")));
        assertFalse(largeSpec.accepts(ItemKey.of("gregtech:gt.metaitem.01", 17300)));
        assertFalse(largeSpec.accepts(null));
    }

    @Test
    void matchLogicZeroAllocationSolidFastPathMatchesFullItemKeySemantics() {
        // 已归一化的流体名称直接复用原字符串，避免重复分配
        String cleanFluid = "molten.steel";
        assertSame(cleanFluid, ItemKeyAdapter.MatchLogic.normalizeFluidName(cleanFluid));
        assertEquals("molten.steel", ItemKeyAdapter.MatchLogic.normalizeFluidName("fluid:Molten.Steel "));
        assertEquals("iron.molten", ItemKeyAdapter.MatchLogic.normalizeFluidName("ticfluid:Iron.Molten"));

        // 基础注册名前缀边界检查（绝不能把 "ic2:item" 与 "ic2:itemCell" 混淆）
        assertTrue(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluidCell", "IC2:itemFluidCell"));
        assertTrue(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluidCell", "IC2:itemFluidCell#fluid=water"));
        assertFalse(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluid", "IC2:itemFluidCell"));
        assertFalse(ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("minecraft:stone", "minecraft:cobblestone"));

        // 精确固体物品、通配符目标、通配符候选、满/空流体单元以及匠魂 #tic= 签名匹配
        ItemKey bronzePlate = ItemKey.of("gregtech:gt.metaitem.01", 17300, "Bronze Plate");
        ItemKey anyGtMeta = ItemKey.of("gregtech:gt.metaitem.01", ItemKey.WILDCARD_META, "Any");
        ItemKey emptyUfc = ItemKey.of("IC2:itemFluidCell", 0, "Empty UFC");
        ItemKey waterUfc = ItemKey.of("IC2:itemFluidCell#fluid=water", 0, "Water UFC");
        ItemKey ticPick = ItemKey.of("TConstruct:pickaxe#tic=2,1,5", 0, "Cobalt Pickaxe");

        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", 17300, null, null, bronzePlate));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", 11035, null, null, bronzePlate));
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", 17300, null, null, anyGtMeta));
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("gregtech:gt.metaitem.01", ItemKey.WILDCARD_META, null, null, bronzePlate));

        // 空单元 != 满单元；忽略大小写的原始流体名可在零内存分配下匹配 #fluid=water
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, null, null, emptyUfc));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, null, null, waterUfc));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, "Water", null, emptyUfc));
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, "Water", null, waterUfc));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("IC2:itemFluidCell", 0, "lava", null, waterUfc));

        // 匠魂工具签名校验
        assertTrue(ItemKeyAdapter.MatchLogic.matchesSolidFast("TConstruct:pickaxe", 45, null, "#tic=2,1,5", ticPick));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("TConstruct:pickaxe", 0, null, "#tic=1,1,1", ticPick));
        assertFalse(ItemKeyAdapter.MatchLogic.matchesSolidFast("TConstruct:pickaxe", 0, null, null, ticPick));
    }

    // =========================================================================
    //  2. 基于负向哨兵的反射句柄缓存（GtMachineInspector 与桥接层）
    // =========================================================================

    private static class BaseSimulatedMachine {
        @SuppressWarnings("unused")
        private int mTemperature = 425;

        @SuppressWarnings("unused")
        private int secretOutput() {
            return 9000;
        }

        public int getMaxType() {
            return 4;
        }
    }

    private static final class SubSimulatedBoiler extends BaseSimulatedMachine {
    }

    @Test
    void reflectionCacheMemoizesInheritedMembersAndCachesNegativeLookupSentinels() throws Exception {
        SubSimulatedBoiler boiler = new SubSimulatedBoiler();

        // 继承链上的私有字段仅解析一次并持久缓存同一句柄
        assertFalse(GtMachineInspector.ReflectionCache.isFieldCached(SubSimulatedBoiler.class, "mTemperature"));
        Field f1 = GtMachineInspector.ReflectionCache.findField(SubSimulatedBoiler.class, "mTemperature");
        Field f2 = GtMachineInspector.ReflectionCache.findField(SubSimulatedBoiler.class, "mTemperature");
        assertNotNull(f1);
        assertSame(f1, f2, "Repeated findField must return exact cached Field handle");
        assertTrue(GtMachineInspector.ReflectionCache.isFieldCached(SubSimulatedBoiler.class, "mTemperature"));
        assertEquals(425, GtMachineInspector.ReflectionCache.readIntField(boiler, "mTemperature", 20));

        // 不存在的字段写入负向哨兵，确保后续调用不再重复遍历类继承链或抛出异常
        assertNull(GtMachineInspector.ReflectionCache.findField(SubSimulatedBoiler.class, "nonExistentFieldXyz"));
        assertTrue(GtMachineInspector.ReflectionCache.isFieldCached(SubSimulatedBoiler.class, "nonExistentFieldXyz"),
                "Missing field must be recorded in negative-lookup cache");
        assertEquals(77, GtMachineInspector.ReflectionCache.readIntField(boiler, "nonExistentFieldXyz", 77));

        // 公共方法与父类声明方法均支持缓存及负向哨兵快速返回
        Method mPub1 = GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "getMaxType");
        Method mPub2 = GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "getMaxType");
        assertNotNull(mPub1);
        assertSame(mPub1, mPub2);
        assertEquals(4, ((Number) mPub1.invoke(boiler)).intValue());

        Method mPriv = GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "secretOutput");
        assertNotNull(mPriv);
        assertEquals(9000, ((Number) mPriv.invoke(boiler)).intValue());

        assertNull(GtMachineInspector.ReflectionCache.findMethod(SubSimulatedBoiler.class, "missingMethodAbc"));
        assertTrue(GtMachineInspector.ReflectionCache.isMethodCached(SubSimulatedBoiler.class, "missingMethodAbc"));
    }

    // =========================================================================
    //  3. 零寻路原地多方块放置/拆除与渲染优化
    // =========================================================================

    @Test
    void inPlacePlacementPredicateEnforcesHitboxNonOverlapReachAndLos() {
        // 玩家站立在 (10.5, 64.0, 8.5)、眼高 1.62，向 (10, 64, 10) 的顶面 (10.5, 64.0, 10.5) 放置方块
        assertTrue(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 8.5D, 1.62D,
                10, 64, 10,
                10.5D, 64.0D, 10.5D,
                4.15D, true));

        // 当玩家 0.6x1.8 碰撞箱与目标方块重叠时拒绝原地放置（踩在脚下、顶在头部或跨在边缘 x=10.8）
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 10.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 63.0D, 10.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                11.2D, 64.0D, 10.5D, 1.62D, // 11.2 - 0.3 = 10.9 < 11.0 -> X 轴碰撞箱仍重叠！
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));

        // 视线被遮挡或超出触及距离的目标必须拒绝原地放置
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 8.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, false));
        assertFalse(ProjectionMath.canPlaceImmediatelyInPlace(
                10.5D, 64.0D, 3.5D, 1.62D,
                10, 64, 10, 10.5D, 64.0D, 10.5D, 4.15D, true));

        // BlockPlaceAction 与 MineBlockAction 的首 tick 原地立即执行策略
        assertTrue(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(true, 0));
        assertTrue(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(true, 8));
        assertFalse(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(true, 15));
        assertFalse(BlockPlaceAction.VantageLogic.shouldPlaceImmediatelyOnTick1(false, 0));

        assertTrue(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, 0, true));
        assertTrue(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, GtnhToolMatchLogic.SLOT_NONE, true));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, 12, true));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(false, 0, true));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, GtnhToolMatchLogic.SLOT_UNBREAKABLE, false));
        assertFalse(MineBlockAction.InPlacePolicy.shouldStartMiningImmediatelyOnTick1(true, GtnhToolMatchLogic.SLOT_REJECTED_ONLY_AOE, false));
    }

    @Test
    void projectionSchedulerPlacesInPlaceSurroundingBlocksBeforeSteppingOffOwnFeet() {
        // 玩家站在 y=64 的 3x3 地板蓝图中心 (10, 64, 10)：
        // 候选点 0 恰好位于玩家脚下（distSq=0.0，因碰撞箱重叠导致 inPlaceReady=false），
        // 候选点 1 和 2 紧邻身旁，distSq=1.0 和 2.0（inPlaceReady=true -> 零寻路原地秒放！）。
        List<ProjectionMath.BuildCandidate> cands = Arrays.asList(
                new ProjectionMath.BuildCandidate(0, 64, true, true, 0.0, false),
                new ProjectionMath.BuildCandidate(1, 64, true, true, 2.0, true),
                new ProjectionMath.BuildCandidate(2, 64, true, true, 1.0, true)
        );
        assertEquals(2, ProjectionMath.selectNextCandidateIndex(cands),
                "Must place nearest non-overlapping inPlaceReady block first without walking off current spot");
    }

    @Test
    void demolitionPickNextTargetPrefersImmediateSafeTopDownReachBeforeWalkingAcrossRoom() {
        java.util.Map<BlockPos3, DemolitionManager.DemolitionTarget> targets = new java.util.LinkedHashMap<>();
        BlockPos3 feet = new BlockPos3(0, 64, 0);

        // 房间另一侧较远且更高的结构（distSq = 144 + 9 = 153 > 18.0）
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(12, 67, 0), "FarRoof", null);
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(12, 66, 0), "FarWall", null);

        // 玩家正脚下踩着的地板方块（绝不能优先向下挖空自己脚下！）
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(0, 63, 0), "OwnFloor", null);

        // x=2 处触手可及的 3 格高近处立柱（distSq = 4..8 <= 18.0）
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(2, 64, 0), "NearBase", null);
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(2, 65, 0), "NearMid", null);
        DemolitionManager.DedupPolicy.putOrReuseTarget(targets, new BlockPos3(2, 66, 0), "NearTop", null);

        // 第 1 步：优先挖掘触手可及的近处柱顶 NearTop (2,66,0)，而非跑 12 格去拆远处屋顶 FarRoof (12,67,0)
        DemolitionManager.DemolitionTarget t1 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t1);
        assertEquals(new BlockPos3(2, 66, 0), t1.pos);
        targets.remove(t1.pos);

        // 第 2 步：此时 NearMid (2,65,0) 上方已清空 -> 原地立即挖掘！
        DemolitionManager.DemolitionTarget t2 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t2);
        assertEquals(new BlockPos3(2, 65, 0), t2.pos);
        targets.remove(t2.pos);

        // 第 3 步：此时 NearBase (2,64,0) 上方已清空 -> 原地立即挖掘！
        DemolitionManager.DemolitionTarget t3 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t3);
        assertEquals(new BlockPos3(2, 64, 0), t3.pos);
        targets.remove(t3.pos);

        // 第 4 步：近处立柱拆完；OwnFloor (0,63,0) 垫在脚下，因此按自顶向下顺序优先拆 FarRoof (12,67,0)！
        DemolitionManager.DemolitionTarget t4 = DemolitionManager.ReachPriorityPolicy.pickNextTargetFromMap(targets, feet);
        assertNotNull(t4);
        assertEquals(new BlockPos3(12, 67, 0), t4.pos);
    }

    @Test
    void demolitionReachPolicyNeverUndercutsTallColumnWithOutOfReachUpperBlocks() {
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        // x=2 处的 7 格高立柱（y=64..70）：虽然 y=67 满足 distSq=13<=18，但上方仍压着 y=68..70 待拆方块！
        List<BlockPos3> tower = Arrays.asList(
                new BlockPos3(2, 64, 0),
                new BlockPos3(2, 67, 0),
                new BlockPos3(2, 68, 0),
                new BlockPos3(2, 70, 0)
        );
        int chosen = DemolitionManager.ReachPriorityPolicy.selectNextPositionIndex(tower, feet);
        assertEquals(3, chosen, "Must NOT undercut y=67 while y=68 is queued directly above it; pick top y=70");

        // 同时测试 n > 16 时的 O(1) maxYByColumn 分支：混入远处低海拔方块后，索引 3（y=70）依然胜出
        List<BlockPos3> largeBatch = new ArrayList<>(tower);
        for (int k = 0; k < 20; k++) {
            largeBatch.add(new BlockPos3(20 + k, 64, 20));
        }
        assertEquals(3, DemolitionManager.ReachPriorityPolicy.selectNextPositionIndex(largeBatch, feet));
    }

    @Test
    void zeroAllocationArrowBufferAndRotationHelpersMatchCanonicalGeometry() {
        double[] buf = new double[18];
        int[][] dirs = {
                {0, 0, -1}, {1, 0, 0}, {0, 0, 1}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}
        };
        for (int[] d : dirs) {
            double[] expected = ProjectionMath.computeFacingFaceArrowSegments(12, 65, -8, d[0], d[1], d[2]);
            int written = ProjectionMath.computeFacingFaceArrowSegments(12, 65, -8, d[0], d[1], d[2], buf);
            assertEquals(18, written);
            assertArrayEquals(expected, buf, 1.0E-12D);
        }
        assertEquals(0, ProjectionMath.computeFacingFaceArrowSegments(0, 64, 0, 0, 0, 0, buf));

        for (int rot = -4; rot <= 7; rot++) {
            int[] expected = MultiblockStructureExtractor.PureMath.rotateOffset(3, -2, -5, rot);
            assertEquals(expected[0], ProjectionMath.rotateOffsetX(3, -5, rot));
            assertEquals(expected[2], ProjectionMath.rotateOffsetZ(3, -5, rot));
        }
    }

    @Test
    void sourceGuardsVerifyZeroPerFrameAllocationsAndCachedHotPaths() throws Exception {
        String adapterSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/production/recipe/ItemKeyAdapter.java")),
                StandardCharsets.UTF_8);
        assertTrue(adapterSrc.contains("ITEM_REGISTRY_CACHE"));
        assertTrue(adapterSrc.contains("ORE_TAGS_CACHE"));
        assertTrue(adapterSrc.contains("cachedUniversalFluidCellKey"));
        assertTrue(adapterSrc.contains("matchesSolidFast("));

        String rendererSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/building/projection/ProjectionRenderer.java")),
                StandardCharsets.UTF_8);
        assertFalse(rendererSrc.contains("new float[]{"),
                "ProjectionRenderer must use preallocated static RGB palettes instead of per-frame float[] allocations");
        assertFalse(rendererSrc.contains("new BlockPos3("),
                "ProjectionRenderer must not allocate temporary BlockPos3 instances per frame");
        assertTrue(rendererSrc.contains("copyProjectionsTo("));
        assertTrue(rendererSrc.contains("copyTargetsTo("));
        assertTrue(rendererSrc.contains("arrowSegsBuf"));

        String bridgeSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/compat/UnifiedStorageBridge.java")),
                StandardCharsets.UTF_8);
        assertFalse(bridgeSrc.contains("aeStack.getClass().getMethod("),
                "UnifiedStorageBridge must use cached Method handles when iterating ME ItemRepo");
    }
}
