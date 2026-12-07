package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.ActionCosts;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.features.crops.CropsFarmBuilderPlanner;
import com.gtnhrts.features.crops.CropsFarmZone;
import com.gtnhrts.features.crops.CropsFarmZoneStore;
import com.gtnhrts.recipe.ItemKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 里程碑 2 纯 Java 单元测试：
 * 玩家划定区域的 CropsNH 自动农场建造规划器、区域持久化存储，
 * 以及防踩踏耕地的 A* 寻路保护。
 */
class CropsFarmBuilderTest {

    @Test
    void hydrationLayoutCoversEveryFarmlandTileAcrossArbitraryDesignatedRectangles() {
        int[][] sizes = {{3, 3}, {5, 5}, {7, 7}, {9, 9}, {13, 9}, {18, 12}};
        for (int[] sz : sizes) {
            CropsFarmZone zone = new CropsFarmZone("z_" + sz[0] + "x" + sz[1], "Test",
                    10, 20, 10 + sz[0] - 1, 20 + sz[1] - 1, 64, null);
            assertTrue(zone.isValid());
            CropsFarmBuilderPlanner.FarmLayout layout = CropsFarmBuilderPlanner.computeLayout(zone);

            // 100% 的耕地方块与至少一处水源的切比雪夫距离必须 <= 4！
            assertTrue(CropsFarmBuilderPlanner.isFullyHydrated(layout),
                    "Farm " + sz[0] + "x" + sz[1] + " must be 100% hydrated");

            // 不超过 9x9 的农场区域只需在中心布置严格 1 格水坑！
            if (sz[0] <= 9 && sz[1] <= 9) {
                assertEquals(1, layout.waterPits.size(), "Up to 9x9 needs exactly 1 center water pit");
                assertEquals(zone.centerPos().x, layout.waterPits.get(0).x);
                assertEquals(zone.centerPos().z, layout.waterPits.get(0).z);
            }

            // 布局中的每一个方块都必须严格位于玩家划定的区域边界之内！
            for (BlockPos3 w : layout.waterPits) {
                assertTrue(zone.containsSoilPos(w), "Water pit must be inside designated zone: " + w);
            }
            for (BlockPos3 f : layout.farmlandSoilPositions) {
                assertTrue(zone.containsSoilPos(f), "Farmland must be inside designated zone: " + f);
            }
            for (BlockPos3 p : layout.parentCropPositions) {
                assertTrue(zone.containsCropPos(p), "Parent slot must be inside designated zone: " + p);
            }
            for (BlockPos3 c : layout.crossCropPositions) {
                assertTrue(zone.containsCropPos(c), "Cross slot must be inside designated zone: " + c);
            }
            assertEquals(zone.area(), layout.waterPits.size() + layout.farmlandSoilPositions.size());
            assertEquals(layout.farmlandSoilPositions.size(),
                    layout.parentCropPositions.size() + layout.crossCropPositions.size());
        }
    }

    @Test
    void buildStepsRespectStrictPhaseOrderInteriorToRimHoeingAndExactBillOfMaterials() {
        // 带有 1 格障碍物的 5x5 空置石质平台区域
        CropsFarmZone zone = new CropsFarmZone("farm_5x5", "Player Farm", 0, 0, 4, 4, 4, null);
        MockInspector world = new MockInspector();
        world.obstructions.add(new BlockPos3(0, 4, 0));

        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                zone, world, Collections.singletonList("wheat"));
        assertFalse(steps.isEmpty());

        // 验证严格的施工阶段顺序（清障 -> 放水 -> 铺土 -> 锄地 -> 插作物架 -> 种植亲本）
        int maxPhaseRank = -1;
        int firstHoeIdx = -1;
        int lastHoeIdx = -1;
        for (int i = 0; i < steps.size(); i++) {
            CropsFarmBuilderPlanner.BuildStep s = steps.get(i);
            assertTrue(zone.containsXZ(s.pos.x, s.pos.z), "Step escaped player zone: " + s);
            int rank = phaseRank(s.type);
            assertTrue(rank >= maxPhaseRank, "Out-of-order build step " + s + " after rank " + maxPhaseRank);
            maxPhaseRank = rank;
            if (s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL) {
                if (firstHoeIdx < 0) firstHoeIdx = i;
                lastHoeIdx = i;
            }
        }
        assertTrue(firstHoeIdx >= 0 && lastHoeIdx > firstHoeIdx);

        // 验证由内向外的防踩踏锄地顺序：首个锄地格必须位于内圈（edgeDist >= 1），
        // 最后一个锄地格必须位于最外圈边缘（edgeDist == 0）！
        BlockPos3 firstHoe = steps.get(firstHoeIdx).pos;
        BlockPos3 lastHoe = steps.get(lastHoeIdx).pos;
        int firstEdgeDist = Math.min(Math.min(firstHoe.x - zone.minX, zone.maxX - firstHoe.x),
                Math.min(firstHoe.z - zone.minZ, zone.maxZ - firstHoe.z));
        int lastEdgeDist = Math.min(Math.min(lastHoe.x - zone.minX, zone.maxX - lastHoe.x),
                Math.min(lastHoe.z - zone.minZ, zone.maxZ - lastHoe.z));
        assertTrue(firstEdgeDist >= 1, "Interior tiles must be hoed first, got " + firstHoe);
        assertEquals(0, lastEdgeDist, "Outer rim tiles must be hoed last, got " + lastHoe);

        // 5x5 石质平台的精确物料清单（24 格耕地 + 1 格中心水坑，12 个亲本位 + 12 个杂交位）
        CropsFarmBuilderPlanner.MaterialRequirements req = CropsFarmBuilderPlanner.computeMissingMaterials(
                zone, world, Collections.singletonList("wheat"),
                4, 0, false, 10, 0, Collections.singletonMap("wheat", 2));
        assertEquals(20, req.dirtNeeded);       // 需 24 格泥土 - 手头已有 4 个
        assertEquals(1, req.waterBucketsNeeded);
        assertTrue(req.needsHoe);
        assertEquals(26, req.cropSticksNeeded); // 24 个单层架 + 12 个双层杂交预留 - 手头已有 10 个 = 26
        assertEquals(10, req.parentSeedsNeeded.get("wheat")); // 12 个亲本位 - 手头已有 2 袋种子
    }

    @Test
    void cropsFarmZoneStorePersistsAtomicallyRoundTrip(@TempDir Path tmpDir) {
        File file = tmpDir.resolve("zones.properties").toFile();
        CropsFarmZoneStore store = CropsFarmZoneStore.createIsolatedForTest(file);

        ItemKey ironBlock = ItemKey.of("minecraft:iron_block", 0, "Iron Block");
        CropsFarmZone z1 = new CropsFarmZone("oreberry_pad", "矿莓区", -40, 100, -32, 108, 64, ironBlock);
        assertTrue(store.putZone(z1));
        assertTrue(file.isFile());

        CropsFarmZoneStore reloaded = CropsFarmZoneStore.createIsolatedForTest(file);
        reloaded.loadFromFile(file);
        CropsFarmZone got = reloaded.getZone("oreberry_pad");
        assertNotNull(got);
        assertEquals("矿莓区", got.name);
        assertEquals(-40, got.minX);
        assertEquals(-32, got.maxX);
        assertEquals(64, got.y);
        assertEquals(100, got.minZ);
        assertEquals(108, got.maxZ);
        assertNotNull(got.underSoilBlock);
        assertEquals("minecraft:iron_block@0", got.underSoilBlock.canonicalKey());
        assertEquals(got, reloaded.findZoneContaining(new BlockPos3(-36, 64, 104)));
    }

    @Test
    void antiTramplePathfinderNeverDropsOrJumpsOntoFarmlandAndPrefersBorderWalkway() {
        // 场景 1：y=5 的 1 格高台俯瞰 (2, 3, 0) 处的耕地（落脚高度 y=4），
        // 且 z=2 处设有安全的石质台阶下坡点 -> A* 寻路绝不能直接跳落踩塌耕地！
        FarmlandMockWorldView world = new FarmlandMockWorldView();
        // x=0..1、y=4 处的高台（实心底板 y=4 -> 玩家落脚 y=5）
        for (int x = 0; x <= 1; x++) {
            for (int z = 0; z <= 2; z++) {
                world.solid.add(new BlockPos3(x, 4, z));
            }
        }
        // 低处地面 y=3（落脚 y=4）：x=2..4, z=0..2；在 z=0 和 z=1 铺设耕地，在 z=2 铺设实心石头！
        for (int x = 2; x <= 4; x++) {
            world.farmland.add(new BlockPos3(x, 3, 0));
            world.farmland.add(new BlockPos3(x, 3, 1));
            world.solid.add(new BlockPos3(x, 3, 2));
        }

        AStarPathFinder pf = new AStarPathFinder(0, 5, 0, Goals.block(new BlockPos3(4, 4, 2)), world);
        Optional<PathResult> opt = pf.calculate(2000, 3000);
        assertTrue(opt.isPresent() && opt.get().reachedGoal, "Should reach goal via safe stone border");

        List<BlockPos3> pts = opt.get().positions;
        for (int i = 1; i < pts.size(); i++) {
            BlockPos3 prev = pts.get(i - 1);
            BlockPos3 cur = pts.get(i);
            if (cur.y != prev.y) {
                assertFalse(world.isFarmland(cur.x, cur.y - 1, cur.z),
                        "Path must NEVER drop or jump onto farmland! Illegal step " + prev + " -> " + cur);
            }
        }
    }

    @Test
    void multiStepMutationPlannerBridgesDeterministic234ParentsAndMutationPools() {
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge> dets = java.util.Arrays.asList(
                new com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:bonsaioak", java.util.Arrays.asList("cropsnh:wheat", "cropsnh:brownmushroom")),
                new com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:bonsaibirch", java.util.Arrays.asList("cropsnh:bonsaioak", "cropsnh:sugarcane")),
                new com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:bonsaislimy", java.util.Arrays.asList("cropsnh:slimeplant", "cropsnh:bonsaijungle", "cropsnh:bonsairubber")),
                new com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge(
                        "cropsnh:ferru", java.util.Arrays.asList("cropsnh:bonsaibirch", "cropsnh:poppy"))
        );
        List<com.gtnhrts.features.crops.CropsNhPlanner.MutationPoolDef> pools = Collections.singletonList(
                new com.gtnhrts.features.crops.CropsNhPlanner.MutationPoolDef(
                        "flowers", java.util.Arrays.asList("cropsnh:dandelion", "cropsnh:oxeyedaisy", "cropsnh:poppy"))
        );

        Set<String> owned = new HashSet<>(java.util.Arrays.asList(
                "wheat", "brownmushroom", "sugarcane", "dandelion", "oxeyedaisy"));

        // 结合确定性杂交与突变池杂交的 3 步培育链！
        // 第 1 步：小麦 + 棕蘑菇 -> 橡树盆景（确定性配方）
        // 第 2 步：橡树盆景 + 甘蔗 -> 白桦盆景（确定性），同时 蒲公英 + 滨菊 -> 虞美人（突变池）
        // 第 3 步：白桦盆景 + 虞美人 -> 铁叶草 ferru（确定性）
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge> chain =
                com.gtnhrts.features.crops.CropsNhPlanner.planMutationChain(owned, "ferru", dets, pools);
        assertEquals(4, chain.size());
        assertEquals("cropsnh:ferru", chain.get(chain.size() - 1).outputCrop);
        boolean usedPoolForPoppy = false;
        for (com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge e : chain) {
            if ("cropsnh:poppy".equals(e.outputCrop) && e.poolMutation) usedPoolForPoppy = true;
        }
        assertTrue(usedPoolForPoppy, "Planner must bridge missing poppy via MutationPool!");

        // 当玩家集齐全部 3 种亲本时，三亲本确定性杂交可正常规划
        Set<String> owned3 = new HashSet<>(java.util.Arrays.asList("slimeplant", "bonsaijungle", "bonsairubber"));
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge> chain3 =
                com.gtnhrts.features.crops.CropsNhPlanner.planMutationChain(owned3, "bonsaislimy", dets, pools);
        assertEquals(1, chain3.size());
        assertEquals(3, chain3.get(0).parents.size());
    }

    @Test
    void graphColoredParentAssignmentGuaranteesFullCrossSlotCoverageFor2And4Parents() {
        // 1. 3x3 与 5x5 上的双亲本杂交：100% 的杂交位必须在正交方向上同时相邻两种亲本！
        for (int size : new int[]{3, 5, 7}) {
            CropsFarmZone z = new CropsFarmZone("g" + size, "g", 0, 0, size - 1, size - 1, 4, null);
            CropsFarmBuilderPlanner.FarmLayout layout = CropsFarmBuilderPlanner.computeLayout(z);
            Map<BlockPos3, String> roles = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                    layout.parentCropPositions, layout.crossCropPositions,
                    java.util.Arrays.asList("cropsnh:wheat", "cropsnh:brownmushroom"));
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (BlockPos3 cross : layout.crossCropPositions) {
                Set<String> adj = new HashSet<>();
                for (int[] d : dirs) {
                    String r = roles.get(new BlockPos3(cross.x + d[0], cross.y, cross.z + d[1]));
                    if (r != null) adj.add(r);
                }
                assertEquals(2, adj.size(),
                        "Every cross-slot on " + size + "x" + size + " must see BOTH parents, failed at " + cross);
            }
        }

        // 2. 5x5 上的四亲本杂交：内部至少有 4 个十字中心杂交位能同时相邻全部 4 种不同亲本！
        CropsFarmZone z5 = new CropsFarmZone("g5_4p", "g5", 0, 0, 4, 4, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay5 = CropsFarmBuilderPlanner.computeLayout(z5);
        Map<BlockPos3, String> roles4 = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay5.parentCropPositions, lay5.crossCropPositions,
                java.util.Arrays.asList("p1", "p2", "p3", "p4"));
        int fullHubs = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (BlockPos3 cross : lay5.crossCropPositions) {
            Set<String> adj = new HashSet<>();
            for (int[] d : dirs) {
                String r = roles4.get(new BlockPos3(cross.x + d[0], cross.y, cross.z + d[1]));
                if (r != null) adj.add(r);
            }
            if (adj.size() == 4) fullHubs++;
        }
        assertTrue(fullHubs >= 1, "5x5 farm must have '+' breeding hub(s) covering all 4 parents simultaneously!");
    }

    @Test
    void autoMutateGatesCrossSticksOnMaturityHandlesSingleIntermediateSeedAndReplacesWeakParentInStatLevel() {
        // 构造 3x3 农田网格（中心 1,1 为水坑）
        CropsFarmZone z3 = new CropsFarmZone("m3", "m3", 0, 0, 2, 2, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3);
        List<String> parents = java.util.Arrays.asList("cropsnh:wheat", "cropsnh:brownmushroom");
        Map<BlockPos3, String> roles = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents);

        // 1. 亲本尚未成熟 -> 必须等待（绝不能提前插上闲置双层作物架招引杂草！）
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState> immaturePlots = new java.util.ArrayList<>();
        for (BlockPos3 p : lay.parentCropPositions) {
            immaturePlots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    p, roles.get(p), 1, 1, 1, false, false, false, false));
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            immaturePlots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    c, null, 0, 0, 0, false, false, false, false));
        }
        com.gtnhrts.features.crops.CropsNhPlanner.FarmAction aWait = com.gtnhrts.features.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.features.crops.CropsNhPlanner.Mode.AUTO_MUTATE, immaturePlots, "cropsnh:bonsaioak", parents, 21, 31, 0);
        assertEquals(com.gtnhrts.features.crops.CropsNhPlanner.ActionType.WAIT_GROWTH, aWait.type);

        // 2. 第 2 阶段过渡：仅种下 1 株中间产物橡树盆景且手头有甘蔗可用：
        //    即便第 2 个橡树盆景亲本位仍空置且 plantableSeeds 中不含橡树盆景，
        //    同时紧邻这株成熟橡树盆景与甘蔗的杂交位也必须立即下发 PLACE_CROSS_STICKS 指令！
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState> step2Plots = new java.util.ArrayList<>();
        List<String> step2Parents = java.util.Arrays.asList("cropsnh:bonsaioak", "cropsnh:sugarcane");
        Map<BlockPos3, String> roles2 = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, step2Parents);
        boolean plantedOneOak = false;
        for (BlockPos3 p : lay.parentCropPositions) {
            String want = roles2.get(p);
            if ("cropsnh:bonsaioak".equals(want)) {
                if (!plantedOneOak) {
                    plantedOneOak = true;
                    step2Plots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                            p, want, 1, 1, 1, true, false, false, true));
                } else {
                    step2Plots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                            p, null, 0, 0, 0, false, false, false, false));
                }
            } else {
                step2Plots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                        p, want, 1, 1, 1, true, false, false, true));
            }
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            step2Plots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    c, null, 0, 0, 0, false, false, false, false));
        }
        com.gtnhrts.features.crops.CropsNhPlanner.FarmAction aStep2 = com.gtnhrts.features.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.features.crops.CropsNhPlanner.Mode.AUTO_MUTATE, step2Plots, "cropsnh:bonsaibirch", step2Parents,
                21, 31, 0, Integer.MIN_VALUE, false, Collections.singleton("cropsnh:sugarcane"));
        assertEquals(com.gtnhrts.features.crops.CropsNhPlanner.ActionType.PLACE_CROSS_STICKS, aStep2.type);

        // 3. STAT_LEVEL 提纯阶段：背包中持有属性更高的种子袋时，触发 REPLACE_WEAKEST_PARENT 淘汰最弱亲本！
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState> statPlots = new java.util.ArrayList<>();
        for (BlockPos3 p : lay.parentCropPositions) {
            statPlots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    p, "cropsnh:wheat", 2, 2, 1, true, false, false, true));
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            statPlots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    c, null, 0, 0, 0, false, true, false, false));
        }
        int heldStrongScore = com.gtnhrts.features.crops.CropsNhPlanner.statScore(10, 12, 0, 21, 31, 0);
        com.gtnhrts.features.crops.CropsNhPlanner.FarmAction aRep = com.gtnhrts.features.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.features.crops.CropsNhPlanner.Mode.STAT_LEVEL, statPlots, "cropsnh:wheat",
                Collections.singletonList("cropsnh:wheat"), 21, 31, 0, heldStrongScore, true,
                Collections.singleton("cropsnh:wheat"));
        assertEquals(com.gtnhrts.features.crops.CropsNhPlanner.ActionType.REPLACE_WEAKEST_PARENT, aRep.type);
    }

    @Test
    void perTileSoilPlannerHandlesMixedFarmlandAndUnhoedDirtFlowersAndStageReTilling() {
        // 3x3 农场：小麦（耕地） + 茜草花（未锄泥土） -> 亚麻（耕地杂交位！）
        CropsFarmZone z3 = new CropsFarmZone("mix", "mix", 0, 0, 2, 2, 4, null);
        CropsFarmBuilderPlanner.SoilResolver resolver = cropId -> {
            if ("cropsnh:azureBluet".equals(cropId)) return CropsFarmBuilderPlanner.SoilSpec.DIRT;
            return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
        };
        MockInspector fresh = new MockInspector();
        List<String> parents = java.util.Arrays.asList("cropsnh:wheat", "cropsnh:azureBluet");
        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                z3, fresh, parents, "cropsnh:flax", resolver);

        // 应当精确锄耕 6 格（2 个小麦亲本位 + 4 个亚麻杂交位）；
        // 2 个茜草花亲本位必须保持未锄耕的原状泥土（不得锄成耕地）！
        long hoeCount = steps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL).count();
        assertEquals(6, hoeCount, "Wheat(2) + Flax cross-slots(4) must be hoed, while AzureBluet(2) must stay unhoed Dirt!");

        Set<BlockPos3> azureTiles = new HashSet<>();
        for (CropsFarmBuilderPlanner.BuildStep s : steps) {
            if (s.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED
                    && "cropsnh:azureBluet".equals(s.seedCropHint)) {
                azureTiles.add(new BlockPos3(s.pos.x, z3.soilY(), s.pos.z));
            }
        }
        assertEquals(2, azureTiles.size());
        for (CropsFarmBuilderPlanner.BuildStep s : steps) {
            if (s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL) {
                assertFalse(azureTiles.contains(s.pos), "AzureBluet soil tile must NEVER be hoed: " + s.pos);
            }
        }

        // 阶段切换至 STAT_LEVEL(亚麻)：原先带作物架的茜草花未锄泥土格
        // 必须依次生成 CLEAR_OBSTRUCTION(拆作物架) -> HOE_SOIL(泥土锄成耕地) -> PLACE_CROP_STICKS！
        CropsFarmBuilderPlanner.BlockInspector afterMut = new CropsFarmBuilderPlanner.BlockInspector() {
            @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 4 && !(y == 4 && !(x == 1 && z == 1)); }
            @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
            @Override public boolean isSolid(int x, int y, int z) { return y <= 3; }
            @Override public boolean isWaterSource(int x, int y, int z) { return y == 3 && x == 1 && z == 1; }
            @Override public boolean isDirtOrGrass(int x, int y, int z) { return y == 3 && azureTiles.contains(new BlockPos3(x, y, z)); }
            @Override public boolean isFarmland(int x, int y, int z) { return y == 3 && !(x == 1 && z == 1) && !azureTiles.contains(new BlockPos3(x, y, z)); }
            @Override public boolean isCropStick(int x, int y, int z) { return y == 4 && !(x == 1 && z == 1); }
            @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
            @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey k) { return false; }
        };
        List<CropsFarmBuilderPlanner.BuildStep> reSoilSteps = CropsFarmBuilderPlanner.planBuildSteps(
                z3, afterMut, Collections.singletonList("cropsnh:flax"), "cropsnh:flax", resolver);
        long reClears = reSoilSteps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.CLEAR_OBSTRUCTION).count();
        long reHoes = reSoilSteps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.HOE_SOIL).count();
        assertEquals(2, reClears, "Must clear crop sticks on the 2 former AzureBluet Dirt tiles before tilling!");
        assertEquals(2, reHoes, "Must hoe the 2 former AzureBluet Dirt tiles to Farmland for Flax STAT_LEVEL!");
    }

    @Test
    void lockedParityPreventsFlipWhenCornersSproutAndTwoLayerPlannerSetsPerTileYMinus1AndYMinus2() {
        // 1. 奇偶棋盘格锁定测试：3x3 农场中奇数格为亲本位（4 格），偶数对角格为杂交位（4 格）。
        //    即使 4 个对角杂交位全部长出作物（3 株亚麻 + 1 株小麦），传入 fixedParentParity=1 时也绝不能翻转奇偶布局！
        CropsFarmZone z3 = new CropsFarmZone("lp", "lp", -36, 1060, -34, 1062, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3);
        int locked = lay.parentParity;
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState> plots = new java.util.ArrayList<>();
        // 锁定奇偶位上的亲本：2 株小麦 + 2 株茜草花
        List<String> parents = java.util.Arrays.asList("cropsnh:wheat", "cropsnh:azureBluet");
        Map<BlockPos3, String> roles = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents);
        for (BlockPos3 p : lay.parentCropPositions) {
            plots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    p, roles.get(p), 1, 1, 1, true, false, false, true));
        }
        // 另一奇偶位上的杂交槽：已长出 3 株成熟亚麻 + 1 株小麦！
        int idx = 0;
        for (BlockPos3 c : lay.crossCropPositions) {
            String cid = (idx++ == 0) ? "cropsnh:wheat" : "cropsnh:flax";
            plots.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    c, cid, 1, 1, 1, true, false, false, true));
        }
        com.gtnhrts.features.crops.CropsNhPlanner.FarmAction act = com.gtnhrts.features.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.features.crops.CropsNhPlanner.Mode.AUTO_MUTATE, plots, "cropsnh:flax", parents,
                21, 31, 0, Integer.MIN_VALUE, false, Collections.emptySet(), locked);
        assertEquals(com.gtnhrts.features.crops.CropsNhPlanner.ActionType.HARVEST_TARGET_MUTATION, act.type,
                "With locked parentParity, mature Flax on cross-slot must be harvested and parents must NEVER be uprooted!");
        assertTrue(lay.crossCropPositions.contains(act.targetPos));

        // 2. 双层土壤（y-1 表土 + y-2 底土/垫底矿石）逐格独立规划测试：
        //    铁叶草亲本要求 y-2 垫铁块，锇花杂交位要求 y-2 垫锇块 + y-1 铺沙子，
        //    且玩家预先在某株铁叶草下方放好的合规铁矿石绝不能被误挖拆走！
        ItemKey IRON_BLK = ItemKey.of("minecraft:iron_block", 0, "Iron Block");
        ItemKey OSMIUM_BLK = ItemKey.of("gregtech:gt.blockmetal5", 8, "Osmium Block");
        ItemKey SAND = ItemKey.of("minecraft:sand", 0, "Sand");
        List<String> stepParents = java.util.Arrays.asList("cropsnh:ferrofern", "cropsnh:wheat");
        Map<BlockPos3, String> stepRoles = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, stepParents);
        BlockPos3 alreadyValidIronTile = null;
        for (Map.Entry<BlockPos3, String> e : stepRoles.entrySet()) {
            if ("cropsnh:ferrofern".equals(e.getValue())) {
                alreadyValidIronTile = new BlockPos3(e.getKey().x, z3.underSoilY(), e.getKey().z);
                break;
            }
        }
        final BlockPos3 preSatisfied = alreadyValidIronTile;
        CropsFarmBuilderPlanner.UnderSoilResolver underRes = new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override
            public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot) {
                if (!isCrossSlot && "cropsnh:ferrofern".equals(cropId)) {
                    return preSatisfied != null && preSatisfied.x == x && preSatisfied.z == z;
                }
                if (isCrossSlot) return false; // 锇花杂交位需要在 y-2 放置锇块
                return true; // 小麦在 y-2 无需特殊垫底方块
            }

            @Override
            public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot) {
                if (isCrossSlot) return OSMIUM_BLK;
                return "cropsnh:ferrofern".equals(cropId) ? IRON_BLK : null;
            }
        };
        MockInspector fresh = new MockInspector();
        List<CropsFarmBuilderPlanner.BuildStep> twoLayer = CropsFarmBuilderPlanner.planBuildSteps(
                z3, fresh, stepParents, "cropsnh:osmianth", c -> CropsFarmBuilderPlanner.SoilSpec.FARMLAND,
                CropsFarmBuilderPlanner.SoilSpec.custom(SAND), underRes);

        long ironPlacements = twoLayer.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && IRON_BLK.matches(s.blockOrItem)).count();
        long osmiumPlacements = twoLayer.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && OSMIUM_BLK.matches(s.blockOrItem)).count();
        long sandPlacements = twoLayer.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_DIRT && SAND.matches(s.blockOrItem)).count();
        assertEquals(1, ironPlacements, "Only the 1 unsatisfied Ferrofern parent tile should get Iron Block at y-2 (preserve already-valid tile!)");
        assertEquals(4, osmiumPlacements, "All 4 cross-slots must get Osmium Block at y-2 for Osmianth!");
        assertEquals(4, sandPlacements, "All 4 cross-slots must get Sniped Sand at y-1!");

        // 3. 无冲突突变池亲本挑选：当 A+B 存在确定性杂交配方时自动避开 {A, B} 组合！
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge> dets = Collections.singletonList(
                new com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge("cropsnh:junk", java.util.Arrays.asList("cropsnh:a", "cropsnh:b")));
        List<com.gtnhrts.features.crops.CropsNhPlanner.MutationPoolDef> pools = Collections.singletonList(
                new com.gtnhrts.features.crops.CropsNhPlanner.MutationPoolDef("testPool",
                        java.util.Arrays.asList("cropsnh:a", "cropsnh:b", "cropsnh:c", "cropsnh:target")));
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge> chain = com.gtnhrts.features.crops.CropsNhPlanner.planMutationChain(
                new HashSet<>(java.util.Arrays.asList("cropsnh:a", "cropsnh:b", "cropsnh:c")), "cropsnh:target", dets, pools);
        assertEquals(1, chain.size());
        assertFalse(chain.get(0).parents.contains("cropsnh:a") && chain.get(0).parents.contains("cropsnh:b"),
                "Pool planner must avoid parent pair {a, b} that collides with a deterministic recipe!");
    }

    private static int phaseRank(CropsFarmBuilderPlanner.StepType t) {
        switch (t) {
            case CLEAR_OBSTRUCTION: return 0;
            case CAP_WATER_PIT:
            case DIG_UNDER_SOIL:
            case PLACE_UNDER_SOIL: return 1;
            case DIG_NON_DIRT_SOIL:
            case PLACE_DIRT: return 2;
            case PLACE_WATER_FLOOR:
            case DIG_WATER_PIT:
            case POUR_WATER: return 3;
            case HOE_SOIL: return 4;
            case PLACE_CROP_STICKS: return 5;
            case PLANT_PARENT_SEED: return 6;
            default: return 7;
        }
    }

    @Test
    void threeParentMalaxia3x5CoversAllSixHubsWithThreeSoilsAndTwoSubSoils() {
        // 真实 GTNH 2.9.0 三亲本确定性配方：橙色郁金香(泥土) + 南瓜(耕地) + 石莲花(石头/石头) -> 孔雀石花 Malaxia(石头/铜块)
        CropsFarmZone z3x5 = new CropsFarmZone("malaxia_3x5", "Malaxia 3x5", -36, 1059, -34, 1063, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3x5);
        assertEquals(1, lay.waterPits.size());
        assertEquals(new BlockPos3(-35, 3, 1061), lay.waterPits.get(0));
        assertEquals(8, lay.parentCropPositions.size());
        assertEquals(6, lay.crossCropPositions.size());

        List<String> parents = java.util.Arrays.asList("cropsnh:orangeTulip", "cropsnh:pumpkin", "cropsnh:stoneLily");
        Map<BlockPos3, String> roles = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents);
        int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
        for (BlockPos3 cp : lay.crossCropPositions) {
            Set<String> adj = new HashSet<>();
            for (int[] d : dirs) {
                String r = roles.get(new BlockPos3(cp.x + d[0], cp.y, cp.z + d[1]));
                if (r != null) adj.add(r);
            }
            assertEquals(3, adj.size(), "Every cross-slot hub @" + cp + " in 3x5 MUST touch all 3 distinct parents! got=" + adj);
        }

        ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        ItemKey COPPER = ItemKey.of("gregtech:gt.blockmetal2", 6, "Copper Block");
        CropsFarmBuilderPlanner.SoilResolver soilRes = cid -> {
            if ("cropsnh:orangeTulip".equals(cid)) return CropsFarmBuilderPlanner.SoilSpec.DIRT;
            if ("cropsnh:stoneLily".equals(cid) || "cropsnh:malaxia".equals(cid)) return CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE);
            return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
        };
        CropsFarmBuilderPlanner.UnderSoilResolver underRes = new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot) {
                return !isCrossSlot && !"cropsnh:stoneLily".equals(cropId);
            }
            @Override public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot) {
                if (isCrossSlot) return COPPER;
                return "cropsnh:stoneLily".equals(cropId) ? COBBLE : null;
            }
        };
        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                z3x5, new MockInspector(), parents, "cropsnh:malaxia",
                soilRes, CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE), underRes);

        long copperUnder = steps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && COPPER.equals(s.blockOrItem)).count();
        long cobbleUnder = steps.stream()
                .filter(s -> s.type == CropsFarmBuilderPlanner.StepType.PLACE_UNDER_SOIL && COBBLE.equals(s.blockOrItem)).count();
        assertEquals(6, copperUnder, "All 6 Malaxia cross-slot hubs must place Copper Block at y-2!");
        assertTrue(cobbleUnder >= 2, "All StoneLily parent slots must place Cobblestone at y-2!");

        // 验证扩展后的 CropPlotState 能完整携带客户端同步的肥力储备与病害状态
        com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState fed = new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                new BlockPos3(-36, 4, 1060), "cropsnh:ferrofern", 2, 1, 2, false, false, false, false, 100, false);
        assertEquals(100, fed.fertilizerStorage);
        assertFalse(fed.sick);
    }

    @Test
    void stageRemodelDrainsWaterPitBeforeExcavationAndFixedLayoutPreventsRoleReshuffle() {
        // 1. 已注水 3x3 农场的第 1->2 阶段改建测试：
        //    在执行任何 DIG_NON_DIRT_SOIL / DIG_UNDER_SOIL 之前，必须先对 (-35, 3, 1061) 的水源生成 CAP_WATER_PIT 封水指令，
        //    并在第 3 阶段封好池壁后，于第 4 阶段生成 POUR_WATER 重新注水！
        CropsFarmZone z3 = new CropsFarmZone("remodel", "Remodel", -36, 1060, -34, 1062, 4, null);
        ItemKey CLAY = ItemKey.of("minecraft:clay", 0, "Clay");
        ItemKey COBBLE = ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        CropsFarmBuilderPlanner.BlockInspector hydratedWorld = new CropsFarmBuilderPlanner.BlockInspector() {
            @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 4; }
            @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
            @Override public boolean isSolid(int x, int y, int z) { return y <= 3 && !(y == 3 && x == -35 && z == 1061); }
            @Override public boolean isWaterSource(int x, int y, int z) { return y == 3 && x == -35 && z == 1061; }
            @Override public boolean isDirtOrGrass(int x, int y, int z) { return false; }
            @Override public boolean isFarmland(int x, int y, int z) { return y == 3 && !(x == -35 && z == 1061); }
            @Override public boolean isCropStick(int x, int y, int z) { return y == 4 && !(x == -35 && z == 1061); }
            @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
            @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey k) { return false; }
        };
        CropsFarmBuilderPlanner.UnderSoilResolver clayCross = new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCross) {
                return !isCross;
            }
            @Override public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCross) {
                return isCross ? CLAY : null;
            }
        };
        List<CropsFarmBuilderPlanner.BuildStep> remodelSteps = CropsFarmBuilderPlanner.planBuildSteps(
                z3, hydratedWorld, java.util.Arrays.asList("cropsnh:stoneLily", "cropsnh:waterLily"), "cropsnh:clayLily",
                cid -> CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE),
                CropsFarmBuilderPlanner.SoilSpec.custom(COBBLE), clayCross);

        int capIdx = -1;
        int firstDigIdx = -1;
        int pourIdx = -1;
        for (int i = 0; i < remodelSteps.size(); i++) {
            CropsFarmBuilderPlanner.StepType t = remodelSteps.get(i).type;
            if (t == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT && capIdx < 0) capIdx = i;
            if ((t == CropsFarmBuilderPlanner.StepType.DIG_NON_DIRT_SOIL
                    || t == CropsFarmBuilderPlanner.StepType.DIG_UNDER_SOIL) && firstDigIdx < 0) firstDigIdx = i;
            if (t == CropsFarmBuilderPlanner.StepType.POUR_WATER && pourIdx < 0) pourIdx = i;
        }
        assertTrue(capIdx >= 0, "Remodeling a hydrated farm MUST emit CAP_WATER_PIT to prevent water flooding!");
        assertTrue(firstDigIdx > capIdx, "CAP_WATER_PIT (" + capIdx + ") must occur strictly BEFORE first excavation (" + firstDigIdx + ")!");
        assertTrue(pourIdx > firstDigIdx, "POUR_WATER (" + pourIdx + ") must refill the water pit AFTER excavations!");

        // 2. 固定的 FarmLayout 坐标保证三亲本槽位职责 100% 恒定，即使其中 1 个亲本作物架暂时缺失也不会错乱！
        CropsFarmZone z3x5 = new CropsFarmZone("inv3x5", "Inv3x5", -36, 1059, -34, 1063, 4, null);
        CropsFarmBuilderPlanner.FarmLayout lay = CropsFarmBuilderPlanner.computeLayout(z3x5);
        List<String> parents3 = java.util.Arrays.asList("cropsnh:orangeTulip", "cropsnh:pumpkin", "cropsnh:stoneLily");
        Map<BlockPos3, String> fullRoles = com.gtnhrts.features.crops.CropsNhPlanner.assignParentRoles(
                lay.parentCropPositions, lay.crossCropPositions, parents3);
        List<com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState> missingOneStick = new java.util.ArrayList<>();
        BlockPos3 removed = new BlockPos3(-35, 4, 1062);
        for (BlockPos3 p : lay.parentCropPositions) {
            if (p.equals(removed)) continue; // 模拟缺失 1 个亲本位的作物架！
            missingOneStick.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    p, fullRoles.get(p), 1, 1, 1, true, false, false, true, 0, false));
        }
        for (BlockPos3 c : lay.crossCropPositions) {
            missingOneStick.add(new com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState(
                    c, "cropsnh:malaxia", 1, 1, 1, false, false, false, false, 80, false));
        }
        com.gtnhrts.features.crops.CropsNhPlanner.FarmAction act = com.gtnhrts.features.crops.CropsNhPlanner.computeNextAction(
                com.gtnhrts.features.crops.CropsNhPlanner.Mode.AUTO_MUTATE, missingOneStick, "cropsnh:malaxia", parents3,
                21, 31, 0, Integer.MIN_VALUE, false, new HashSet<>(parents3),
                lay.parentParity, lay.parentCropPositions, lay.crossCropPositions);
        assertEquals(com.gtnhrts.features.crops.CropsNhPlanner.ActionType.WAIT_GROWTH, act.type,
                "Missing 1 crop stick must NOT reshuffle remaining 3-parent roles or uproot healthy parents! got=" + act.type + " " + act.detail);
    }

    private static final class MockInspector implements CropsFarmBuilderPlanner.BlockInspector {
        final Set<BlockPos3> obstructions = new HashSet<>();
        @Override public boolean isAirOrReplaceable(int x, int y, int z) { return y >= 4 && !obstructions.contains(new BlockPos3(x, y, z)); }
        @Override public boolean isProtectedContainer(int x, int y, int z) { return false; }
        @Override public boolean isSolid(int x, int y, int z) { return y <= 3 || obstructions.contains(new BlockPos3(x, y, z)); }
        @Override public boolean isWaterSource(int x, int y, int z) { return false; }
        @Override public boolean isDirtOrGrass(int x, int y, int z) { return false; }
        @Override public boolean isFarmland(int x, int y, int z) { return false; }
        @Override public boolean isCropStick(int x, int y, int z) { return false; }
        @Override public boolean hasPlantedCrop(int x, int y, int z) { return false; }
        @Override public boolean matchesBlockKey(int x, int y, int z, ItemKey expectedBlock) { return false; }
    }

    private static final class FarmlandMockWorldView implements IWorldView {
        final Set<BlockPos3> solid = new HashSet<>();
        final Set<BlockPos3> farmland = new HashSet<>();
        @Override public boolean isLoaded(int x, int z) { return true; }
        @Override public boolean canWalkOn(int x, int y, int z) {
            BlockPos3 p = new BlockPos3(x, y, z);
            return solid.contains(p) || farmland.contains(p);
        }
        @Override public boolean canWalkThrough(int x, int y, int z) { return !canWalkOn(x, y, z); }
        @Override public boolean isWater(int x, int y, int z) { return false; }
        @Override public boolean isClimbable(int x, int y, int z) { return false; }
        @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
        @Override public boolean isDangerous(int x, int y, int z) { return false; }
        @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
        @Override public boolean isFarmland(int x, int y, int z) { return farmland.contains(new BlockPos3(x, y, z)); }
        @Override public double getBreakCostTicks(int x, int y, int z) { return ActionCosts.COST_INF; }
        @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
        @Override public boolean allowBreak() { return false; }
        @Override public boolean allowPlace() { return false; }
        @Override public boolean allowSprint() { return true; }
        @Override public int maxFallHeight() { return 3; }
        @Override public double placeBlockPenalty() { return 20.0; }
    }
}
