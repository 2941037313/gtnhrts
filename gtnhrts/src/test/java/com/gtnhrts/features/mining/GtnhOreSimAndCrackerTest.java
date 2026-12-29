package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.PureFnv1a64;
import com.gtnhrts.features.mining.math.PureXstr;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * GTNH 2.9.0 矿脉模拟伪随机数/哈希逐位精确性、矿脉区块网格数学公式、
 * 矿脉生成模拟以及 1.7.10 + GTNH 世界种子逆向推导器的无头 JUnit 5 验证测试。
 */
public class GtnhOreSimAndCrackerTest {

    @Test
    public void testPureXstrMatchesGt5uXstrSpecBitForBit() {
        // 按照 GT XSTR 字节码规范，种子 0 会被特殊映射为 42
        PureXstr zero = new PureXstr(0L);
        assertEquals(42L, zero.getSeed());

        // 精确对齐基准 xorshift64（<<21, >>>35, <<4）位运算状态转移
        long[] seeds = {0L, 1L, 42L, -1234567890123456789L, 0x5DEECE66DL, Long.MAX_VALUE, Long.MIN_VALUE};
        for (long seed : seeds) {
            PureXstr pure = new PureXstr(seed);
            long ref = (seed == 0L) ? 42L : seed;
            assertEquals(ref, pure.getSeed(), "Initial seed mismatch for " + seed);

            for (int i = 0; i < 64; i++) {
                ref ^= (ref << 21);
                ref ^= (ref >>> 35);
                ref ^= (ref << 4);
                int exp100 = ((int) ref) % 100;
                if (exp100 < 0) exp100 = -exp100;
                assertEquals(exp100, pure.nextInt(100), "nextInt(100) mismatch at step " + i);

                ref ^= (ref << 21);
                ref ^= (ref >>> 35);
                ref ^= (ref << 4);
                int exp24 = (int) (ref & ((1L << 24) - 1L));
                assertEquals(exp24, pure.next(24), "next(24) mismatch at step " + i);

                ref ^= (ref << 21);
                ref ^= (ref >>> 35);
                ref ^= (ref << 4);
                float expF = ((int) (ref & ((1L << 24) - 1L))) * (1.0F / (float) (1 << 24));
                assertEquals(expF, pure.nextFloat(), 0.0F, "nextFloat mismatch at step " + i);
                assertEquals(ref, pure.getSeed(), "seed state mismatch at step " + i);
            }
        }
    }

    @Test
    public void testPureFnv1a64MatchesGtnhLibSignedByteExtension() {
        long h = PureFnv1a64.initialState();
        assertEquals(0xcbf29ce484222325L, h);

        // 验证有符号字节转长整型符号位扩展：(byte)0x80 -> -128L（绝非无符号的 +128L！）
        byte neg = (byte) 0x80;
        long expectedSigned = (h ^ (long) neg) * 1099511628211L;
        long wrongUnsigned = (h ^ (neg & 0xFFL)) * 1099511628211L;
        assertEquals(expectedSigned, PureFnv1a64.hashStep(h, neg));
        assertNotEquals(wrongUnsigned, PureFnv1a64.hashStep(h, neg));

        // 验证大端序 int/long 批量哈希步进与逐字节有符号 hashStep 结果完全一致
        long testVal = 0x80FF00AA55CC9911L;
        long manual = h;
        for (int shift = 56; shift >= 0; shift -= 8) {
            byte b = (byte) ((testVal >>> shift) & 0xFF);
            manual = (manual ^ (long) b) * 1099511628211L;
        }
        assertEquals(manual, PureFnv1a64.hashStep(h, testVal));
    }

    @Test
    public void testGtnhOreChunkGridModes() {
        // 等间距矿脉网格（EQUAL_SPACING）：满足 floorMod(cx, 3) == 1 && floorMod(cz, 3) == 1
        assertTrue(GtnhOreSimMath.isOreChunk(1, 1, OregenMode.EQUAL_SPACING));
        assertTrue(GtnhOreSimMath.isOreChunk(4, -2, OregenMode.EQUAL_SPACING));
        assertTrue(GtnhOreSimMath.isOreChunk(-2, -5, OregenMode.EQUAL_SPACING));
        assertFalse(GtnhOreSimMath.isOreChunk(-1, -1, OregenMode.EQUAL_SPACING));
        assertFalse(GtnhOreSimMath.isOreChunk(0, 1, OregenMode.EQUAL_SPACING));

        // 轴对称矿脉网格（AXIS_SYMMETRICAL）：满足 abs(cx) % 3 == 1 && abs(cz) % 3 == 1
        assertTrue(GtnhOreSimMath.isOreChunk(1, 1, OregenMode.AXIS_SYMMETRICAL));
        assertTrue(GtnhOreSimMath.isOreChunk(-1, -1, OregenMode.AXIS_SYMMETRICAL));
        assertTrue(GtnhOreSimMath.isOreChunk(-4, 4, OregenMode.AXIS_SYMMETRICAL));
        assertFalse(GtnhOreSimMath.isOreChunk(-2, -2, OregenMode.AXIS_SYMMETRICAL));
    }

    @Test
    public void testGtnhOreVeinSeedDependsOnlyOnLower48Bits() {
        long baseSeed = 0x1234_5678_9ABC_DEF0L;
        long sameLow48DifferentUpper16 = (0xBEEFL << 48) | (baseSeed & GtnhSeedCrackerMath.MASK_48);

        long oreSeed1 = GtnhOreSimMath.computeOreVeinSeed(baseSeed, 0, 13, -11);
        long oreSeed2 = GtnhOreSimMath.computeOreVeinSeed(sameLow48DifferentUpper16, 0, 13, -11);
        assertEquals(oreSeed1, oreSeed2, "GTNH oreveinSeed must depend exclusively on lower 48 bits of worldSeed");
    }

    @Test
    public void testSimulateVeinInChunkProducesDeterministicBlocks() {
        List<VeinDef> pool = createSyntheticPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        long worldSeed = 20261127L;
        long oreSeed = GtnhOreSimMath.computeOreVeinSeed(worldSeed, 0, 1, 1);
        VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, 0, pool, totalWeight, 1, 1);
        assertNotNull(roll);

        List<PredictedOre> oresA = new ArrayList<>();
        List<PredictedOre> oresB = new ArrayList<>();
        GtnhOreSimMath.simulateVeinInChunk(roll, 1, 1, oresA);
        GtnhOreSimMath.simulateVeinInChunk(roll, 1, 1, oresB);

        assertFalse(oresA.isEmpty(), "Center ore chunk should generate predicted ore blocks");
        assertEquals(oresA.size(), oresB.size());
        for (int i = 0; i < oresA.size(); i++) {
            PredictedOre a = oresA.get(i);
            PredictedOre b = oresB.get(i);
            assertEquals(a.x, b.x);
            assertEquals(a.y, b.y);
            assertEquals(a.z, b.z);
            assertEquals(a.materialId, b.materialId);
            // GT5U 区块化矿脉生成坐标边界：chunkX*16 + 2 .. chunkX*16 + 17
            assertTrue(a.x >= 18 && a.x < 34, "X out of chunkified +2..+17 bounds: " + a.x);
            assertTrue(a.z >= 18 && a.z < 34, "Z out of chunkified +2..+17 bounds: " + a.z);
            assertTrue(a.y >= roll.veinMinY - 1 && a.y <= roll.veinMinY + 7);
        }
    }

    @Test
    public void testStructureChunkPredictionMatchesJavaRandom1710() {
        long worldSeed = -483920194832194812L;
        long s48 = worldSeed & GtnhSeedCrackerMath.MASK_48;
        int rx = -3;
        int rz = 5;
        long salt = StructureType.DESERT_PYRAMID.salt;

        // 严格复刻原版 1.7.10 遗迹生成器 MapGenScatteredFeature 的随机坐标公式
        Random r = new Random((long) rx * 341873128712L + (long) rz * 132897987541L + worldSeed + salt);
        int expectedCx = rx * 32 + r.nextInt(24);
        int expectedCz = rz * 32 + r.nextInt(24);

        int[] actual = GtnhSeedCrackerMath.predictStructureChunk(s48, rx, rz, salt, 32, 24);
        assertEquals(expectedCx, actual[0]);
        assertEquals(expectedCz, actual[1]);

        StructureObs obs = new StructureObs(StructureType.DESERT_PYRAMID, expectedCx, expectedCz);
        assertTrue(obs.isValidRegionOffset());
        assertTrue(GtnhSeedCrackerMath.matchesStructureLow20(s48 & GtnhSeedCrackerMath.MASK_20, obs));
        assertTrue(GtnhSeedCrackerMath.matchesStructureFull(s48, obs));
    }

    @Test
    public void testSeedCrackerRecoversExact48BitAnd64BitSeedWithGtnhVeins() {
        List<VeinDef> pool = createSyntheticPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        // 构造一个高 28 位落在快速可验证测试窗口内的 64 位真实种子，
        // 同时 100% 保持完整的 48 位 LCG 运算与高 16 位全量提升逻辑不打折扣！
        long upper16True = 0xCAFE;
        int upper28True = 0x0002_A7B; // 限定在 [0x0002_000 .. 0x0004_000) 测试窗口内
        int low20True = 0xB4C93;
        long s48True = (((long) upper28True) << 20) | (low20True & GtnhSeedCrackerMath.MASK_20);
        long seed64True = (upper16True << 48) | s48True;

        // 基于真实种子 seed64True 合成 4 处原版 1.7.10 遗迹观测点
        List<StructureObs> structs = new ArrayList<>();
        int[][] regions = {{0, 0}, {1, -1}, {-2, 1}, {2, 2}};
        StructureType[] types = {
                StructureType.DESERT_PYRAMID, StructureType.VILLAGE,
                StructureType.WITCH_HUT, StructureType.JUNGLE_TEMPLE
        };
        for (int i = 0; i < regions.length; i++) {
            int[] chunk = GtnhSeedCrackerMath.predictStructureChunk(
                    s48True, regions[i][0], regions[i][1], types[i].salt, 32, 24);
            structs.add(new StructureObs(types[i], chunk[0], chunk[1]));
        }

        // 基于真实种子 seed64True 合成 3 处 GTNH 矿脉观测样本
        List<GtnhVeinObs> veins = new ArrayList<>();
        for (int ox = 1; ox <= 13 && veins.size() < 3; ox += 3) {
            long oreSeed = GtnhOreSimMath.computeOreVeinSeed(seed64True, 0, ox, 1);
            if (!GtnhOreSimMath.rollChancePasses(oreSeed, 80)) continue;
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, 0, pool, totalWeight, ox, 1);
            assertNotNull(roll);
            veins.add(new GtnhVeinObs(0, "Overworld", ox, 1, roll.vein.internalName,
                    roll.veinMinY, roll.veinMinY + 5, 25));
        }
        assertFalse(veins.isEmpty());

        // 验证第 1 阶段低 20 位筛选能从 1,048,576 个候选中大幅收窄范围并准确包含真实低 20 位
        int[] lowCandidates = GtnhSeedCrackerMath.findValidLow20(structs);
        assertTrue(lowCandidates.length >= 1 && lowCandidates.length <= 16,
                "4 structures should prune 2^20 down to <= 16 low20 candidates, got " + lowCandidates.length);
        boolean foundLow = false;
        for (int lc : lowCandidates) {
            if (lc == low20True) foundLow = true;
        }
        assertTrue(foundLow, "Stage 1 must contain exact low20 bits");

        // 验证第 2 阶段结合遗迹坐标与 GTNH 矿脉样本精确破解出唯一的 48 位状态种子 S48
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicLong checked = new AtomicLong();
        AtomicLong total = new AtomicLong();
        List<Long> cracked48 = GtnhSeedCrackerMath.crackStructureSeeds48(
                structs, veins, pool, totalWeight, 80,
                0x0002_000, 0x0004_000, 8, cancelled, checked, total);
        assertEquals(1, cracked48.size(), "Expected unique S48 match in window");
        assertEquals(s48True, cracked48.get(0).longValue(), "Cracked S48 must match true lower 48 bits");

        // 验证第 3 阶段遍历全部 65,536 个高 16 位前缀将 S48 提升还原出完整的 64 位世界种子
        // （地下油田的 getRandomFluid + getRandomAmount 经过 2 步以上 XSTR 混淆，可充分扩散全部 64 位信息！）
        PureXstr refOilA = new PureXstr(seed64True + 8267L * 3L);
        int oilA1 = refOilA.nextInt(1000), oilA2 = refOilA.next(24);
        PureXstr refOilB = new PureXstr(seed64True + 1L + 8267L * -2L);
        int oilB1 = refOilB.nextInt(1000), oilB2 = refOilB.next(24);
        List<Long> cracked64 = GtnhSeedCrackerMath.lift48To64(cracked48.get(0), cand64 -> {
            PureXstr a = new PureXstr(cand64 + 8267L * 3L);
            if (a.nextInt(1000) != oilA1 || a.next(24) != oilA2) return false;
            PureXstr b = new PureXstr(cand64 + 1L + 8267L * -2L);
            return b.nextInt(1000) == oilB1 && b.next(24) == oilB2;
        }, cancelled, 4);

        assertEquals(1, cracked64.size(), "Expected unique 64-bit seed lift");
        assertEquals(seed64True, cracked64.get(0).longValue(), "Lifted 64-bit seed must equal true worldSeed");
    }

    @Test
    public void testTinkersConstructMultiStageAutoCraftingPlan() {
        // 匠魂全链路自动合成的无头端到端测试：
        // 木板 + 木棍 + 燧石 -> 空白模具(2x2) -> 镐头/手柄/绑定结木模具(模具桌，可重复使用！)
        // -> 燧石镐头 + 木手柄 + 木绑定结(部件加工台) -> 组装出燧石木柄镐(工具站)！
        com.gtnhrts.production.recipe.ItemKey planks = com.gtnhrts.production.recipe.ItemKey.of("minecraft:planks", 0, "Oak Wood Planks");
        com.gtnhrts.production.recipe.ItemKey stick = com.gtnhrts.production.recipe.ItemKey.of("minecraft:stick", 0, "Stick");
        com.gtnhrts.production.recipe.ItemKey flint = com.gtnhrts.production.recipe.ItemKey.of("minecraft:flint", 0, "Flint");
        com.gtnhrts.production.recipe.ItemKey blankPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        com.gtnhrts.production.recipe.ItemKey headPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 2, "Pickaxe Head Pattern");
        com.gtnhrts.production.recipe.ItemKey rodPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 1, "Tool Rod Pattern");
        com.gtnhrts.production.recipe.ItemKey bindPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 9, "Binding Pattern");
        com.gtnhrts.production.recipe.ItemKey flintHead = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxeHead", 3, "Flint Pickaxe Head");
        com.gtnhrts.production.recipe.ItemKey woodRod = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:toolRod", 0, "Wooden Tool Rod");
        com.gtnhrts.production.recipe.ItemKey woodBind = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:binding", 0, "Wooden Binding");
        com.gtnhrts.production.recipe.ItemKey flintPick = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxe#tic=3,0,0", 0, "Flint Pickaxe");

        java.util.Map<ItemKey, List<RecipeStep>> recipes = new java.util.HashMap<>();
        recipes.put(blankPat, java.util.Collections.singletonList(new RecipeStep(
                "craft_blank", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(planks, 2),
                        IngredientSpec.consumed(stick, 2)),
                java.util.Collections.emptyList(), true, blankPat, 1, java.util.Collections.emptyList())));
        recipes.put(headPat, java.util.Collections.singletonList(new RecipeStep(
                "st_head", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                java.util.Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                java.util.Collections.emptyList(), false, headPat, 1, java.util.Collections.emptyList())));
        recipes.put(rodPat, java.util.Collections.singletonList(new RecipeStep(
                "st_rod", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                java.util.Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                java.util.Collections.emptyList(), false, rodPat, 1, java.util.Collections.emptyList())));
        recipes.put(bindPat, java.util.Collections.singletonList(new RecipeStep(
                "st_bind", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                java.util.Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                java.util.Collections.emptyList(), false, bindPat, 1, java.util.Collections.emptyList())));
        recipes.put(flintHead, java.util.Collections.singletonList(new RecipeStep(
                "pb_head", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(headPat),
                        IngredientSpec.consumed(flint, 2)),
                java.util.Collections.emptyList(), false, flintHead, 1, java.util.Collections.emptyList())));
        recipes.put(woodRod, java.util.Collections.singletonList(new RecipeStep(
                "pb_rod", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(rodPat),
                        IngredientSpec.consumed(planks, 1)),
                java.util.Collections.emptyList(), false, woodRod, 1, java.util.Collections.emptyList())));
        recipes.put(woodBind, java.util.Collections.singletonList(new RecipeStep(
                "pb_bind", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(bindPat),
                        IngredientSpec.consumed(planks, 1)),
                java.util.Collections.emptyList(), false, woodBind, 1, java.util.Collections.emptyList())));
        recipes.put(flintPick, java.util.Collections.singletonList(new RecipeStep(
                "ts_pick", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_station", 0, -1, 5,
                Arrays.asList(IngredientSpec.consumed(flintHead, 1),
                        IngredientSpec.consumed(woodRod, 1),
                        IngredientSpec.consumed(woodBind, 1)),
                java.util.Collections.emptyList(), false, flintPick, 1, java.util.Collections.emptyList())));

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(planks, 16);
        stock.put(stick, 16);
        stock.put(flint, 8);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.ticStencilTable(new BlockPos3(1, 64, 0)),
                WorldStation.ticPartBuilder(new BlockPos3(2, 64, 0)),
                WorldStation.ticToolForge(new BlockPos3(3, 64, 0)) // 高级工具锻造台（Tool Forge）向下兼容满足普通工具站（Tool Station）需求！
        );

        ProductionPlan plan = ProductionPlanner.plan(
                flintPick, 2, stock, stations,
                target -> recipes.getOrDefault(target, java.util.Collections.emptyList()));
        assertTrue(plan.success, "Expected Tinkers multi-stage plan to succeed: " + plan.summary);
        // 连续打造 2 把镐子时必须循环复用同 3 个木质模具（仅需消耗 3 个空白模具，绝非 6 个！）
        int blankPatternsCrafted = 0;
        for (ProductionPlan.PlannedStage st : plan.stages) {
            if (st.recipe.primaryOutput.equals(blankPat)) {
                blankPatternsCrafted += st.expectedOutputCount;
            }
        }
        assertEquals(3, blankPatternsCrafted, "Reusable Wooden Patterns should require only 3 Blank Patterns for 2x Pickaxe!");
    }

    @Test
    public void testTinkersSmelteryMetalCastAndMetalPickaxePlan() {
        // 金属铸造端到端规划 DAG 测试：
        // 纸 + 木板 + 圆石 + 铝矿 + 铜矿 + 铁矿（初始 0 个金属铸模！）
        // -> 空白模具 -> 刻木模具 -> 石镐头样件 -> 冶炼炉化水(铝 + 铜) -> 合金化生出铝黄铜
        // -> 浇筑台浇出铝黄铜镐头铸模 -> 冶炼炉化铁水 -> 浇筑台浇出铁镐头(复用铸模！)
        // -> 工具站组装 -> 产出 2 把铁头木柄镐！
        com.gtnhrts.production.recipe.ItemKey paper = com.gtnhrts.production.recipe.ItemKey.of("minecraft:paper", 0, "Paper");
        com.gtnhrts.production.recipe.ItemKey planks = com.gtnhrts.production.recipe.ItemKey.of("minecraft:planks", 0, "Oak Planks");
        com.gtnhrts.production.recipe.ItemKey cobble = com.gtnhrts.production.recipe.ItemKey.of("minecraft:cobblestone", 0, "Cobblestone");
        com.gtnhrts.production.recipe.ItemKey alIngot = com.gtnhrts.production.recipe.ItemKey.of("gt:ingotAl", 0, "Aluminum Ingot");
        com.gtnhrts.production.recipe.ItemKey cuIngot = com.gtnhrts.production.recipe.ItemKey.of("gt:ingotCu", 0, "Copper Ingot");
        com.gtnhrts.production.recipe.ItemKey feIngot = com.gtnhrts.production.recipe.ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");

        com.gtnhrts.production.recipe.ItemKey blankPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        com.gtnhrts.production.recipe.ItemKey headPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 2, "Pickaxe Head Pattern");
        com.gtnhrts.production.recipe.ItemKey rodPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 1, "Tool Rod Pattern");
        com.gtnhrts.production.recipe.ItemKey bindPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 9, "Binding Pattern");
        com.gtnhrts.production.recipe.ItemKey stoneHead = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxeHead", 1, "Stone Pickaxe Head");
        com.gtnhrts.production.recipe.ItemKey anyHead = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxeHead", com.gtnhrts.production.recipe.ItemKey.WILDCARD_META, "Any Pickaxe Head");
        com.gtnhrts.production.recipe.ItemKey headCast = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
        com.gtnhrts.production.recipe.ItemKey ironHead = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxeHead", 2, "Iron Pickaxe Head");
        com.gtnhrts.production.recipe.ItemKey woodRod = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:toolRod", 0, "Wooden Tool Rod");
        com.gtnhrts.production.recipe.ItemKey woodBind = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:binding", 0, "Wooden Binding");
        com.gtnhrts.production.recipe.ItemKey ironPick = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxe#tic=2,0,0", 0, "Iron Pickaxe");

        com.gtnhrts.production.recipe.ItemKey flAl = com.gtnhrts.production.recipe.ItemKey.smelteryFluid("aluminum.molten", "Molten Aluminum");
        com.gtnhrts.production.recipe.ItemKey flCu = com.gtnhrts.production.recipe.ItemKey.smelteryFluid("copper.molten", "Molten Copper");
        com.gtnhrts.production.recipe.ItemKey flAlBrass = com.gtnhrts.production.recipe.ItemKey.smelteryFluid("aluminumbrass.molten", "Molten Aluminum Brass");
        com.gtnhrts.production.recipe.ItemKey flIron = com.gtnhrts.production.recipe.ItemKey.smelteryFluid("iron.molten", "Molten Iron");

        java.util.List<RecipeStep> allRecipes = Arrays.asList(
                new com.gtnhrts.production.recipe.RecipeStep("craft_blank", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(IngredientSpec.consumed(paper, 4)),
                        java.util.Collections.emptyList(), true, blankPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("st_head", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        java.util.Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                        java.util.Collections.emptyList(), false, headPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("st_rod", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        java.util.Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                        java.util.Collections.emptyList(), false, rodPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("st_bind", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        java.util.Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                        java.util.Collections.emptyList(), false, bindPat, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("pb_stone_head", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(IngredientSpec.nonConsumedCatalyst(headPat),
                                IngredientSpec.consumed(cobble, 2)),
                        java.util.Collections.emptyList(), false, stoneHead, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("pb_rod", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(IngredientSpec.nonConsumedCatalyst(rodPat),
                                IngredientSpec.consumed(planks, 1)),
                        java.util.Collections.emptyList(), false, woodRod, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("pb_bind", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(IngredientSpec.nonConsumedCatalyst(bindPat),
                                IngredientSpec.consumed(planks, 1)),
                        java.util.Collections.emptyList(), false, woodBind, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("melt_al", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(IngredientSpec.consumed(alIngot, 1)),
                        java.util.Collections.emptyList(), false, flAl, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("melt_cu", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(IngredientSpec.consumed(cuIngot, 1)),
                        java.util.Collections.emptyList(), false, flCu, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("alloy_albrass", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY, "tconstruct:smeltery", 0, -1, 10,
                        Arrays.asList(IngredientSpec.consumed(flAl, 48),
                                IngredientSpec.consumed(flCu, 16)),
                        java.util.Collections.emptyList(), false, flAlBrass, 64, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("cast_head_cast", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 40,
                        Arrays.asList(IngredientSpec.consumed(flAlBrass, 144),
                                IngredientSpec.consumed(anyHead, 1)),
                        java.util.Collections.emptyList(), false, headCast, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("melt_iron", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(IngredientSpec.consumed(feIngot, 1)),
                        java.util.Collections.emptyList(), false, flIron, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("cast_iron_head", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 60,
                        Arrays.asList(IngredientSpec.consumed(flIron, 144),
                                IngredientSpec.nonConsumedCatalyst(headCast)),
                        java.util.Collections.emptyList(), false, ironHead, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("ts_iron_pick", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_station", 0, -1, 5,
                        Arrays.asList(IngredientSpec.consumed(ironHead, 1),
                                IngredientSpec.consumed(woodRod, 1),
                                IngredientSpec.consumed(woodBind, 1)),
                        java.util.Collections.emptyList(), false, ironPick, 1, java.util.Collections.emptyList())
        );

        IRecipeSource src = target -> {
            java.util.List<RecipeStep> matches = new java.util.ArrayList<>();
            for (RecipeStep r : allRecipes) {
                if (r.primaryOutput.matches(target)) matches.add(r);
            }
            return matches;
        };

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(paper, 16);
        stock.put(planks, 16);
        stock.put(cobble, 16);
        stock.put(alIngot, 4);
        stock.put(cuIngot, 4);
        stock.put(feIngot, 4);

        BlockPos3 smPos = new BlockPos3(0, 64, 0);
        List<WorldStation> stations = Arrays.asList(
                WorldStation.ticStencilTable(new BlockPos3(1, 64, 0)),
                WorldStation.ticPartBuilder(new BlockPos3(2, 64, 0)),
                WorldStation.ticToolStation(new BlockPos3(3, 64, 0)),
                WorldStation.ticSmeltery(smPos),
                WorldStation.ticCastingTable(
                        new BlockPos3(0, 64, 2), smPos,
                        new BlockPos3(0, 65, 2))
        );

        // 故意传入虚拟通用流体单元键，验证匠魂内部流体 ticfluid: 绝不会误触发合成通用流体单元！
        com.gtnhrts.production.recipe.ItemKey dummyUfc = com.gtnhrts.production.recipe.ItemKey.of("IC2:itemFluidCell", 0, "Universal Fluid Cell");
        ProductionPlan plan = ProductionPlanner.plan(
                ironPick, 2, true, stock, stations, src, java.util.Collections.emptyMap(), dummyUfc);
        assertTrue(plan.success, "Expected Metal Cast + Metal Pickaxe plan to succeed: " + plan.summary);
        assertEquals(-1, plan.fluidCellBootstrapStageIndex, "ticfluid: Smeltery stages must NOT trigger GT UFC bootstrap!");

        int castsMade = 0;
        int ironHeadsCast = 0;
        boolean hasAlloy = false;
        for (ProductionPlan.PlannedStage st : plan.stages) {
            if (st.recipe.primaryOutput.equals(headCast)) castsMade += st.expectedOutputCount;
            if (st.recipe.primaryOutput.equals(ironHead)) ironHeadsCast += st.expectedOutputCount;
            if (st.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY) hasAlloy = true;
        }
        assertTrue(hasAlloy, "Plan should include TIC_SMELTERY_ALLOY stage for Aluminum Brass");
        assertEquals(1, castsMade, "Pickaxe Head Cast must be crafted ONCE and reused for both Iron Pickaxes!");
        assertEquals(2, ironHeadsCast, "Should cast 2x Iron Pickaxe Head using the single reusable cast");
    }

    @Test
    public void testTinkersCastingTableEnderPearlPlan() {
        // 在冶炼炉中使用可复用的煎锅铸模 + 250 mB 熔融末影直接浇筑出末影珍珠！
        com.gtnhrts.production.recipe.ItemKey enderDust = com.gtnhrts.production.recipe.ItemKey.of("gt:dustEnderPearl", 0, "Ender Pearl Dust");
        com.gtnhrts.production.recipe.ItemKey flEnder = com.gtnhrts.production.recipe.ItemKey.smelteryFluid("ender", "Liquified Ender");
        com.gtnhrts.production.recipe.ItemKey panCast = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:metalPattern", 10, "Pan Cast");
        com.gtnhrts.production.recipe.ItemKey enderPearl = com.gtnhrts.production.recipe.ItemKey.of("minecraft:ender_pearl", 0, "Ender Pearl");

        java.util.List<RecipeStep> recipes = Arrays.asList(
                new com.gtnhrts.production.recipe.RecipeStep("melt_ender_dust", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(IngredientSpec.consumed(enderDust, 1)),
                        java.util.Collections.emptyList(), false, flEnder, 250, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("cast_ender_pearl", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 50,
                        Arrays.asList(IngredientSpec.consumed(flEnder, 250),
                                IngredientSpec.nonConsumedCatalyst(panCast)),
                        java.util.Collections.emptyList(), false, enderPearl, 1, java.util.Collections.emptyList())
        );
        IRecipeSource src = target -> {
            java.util.List<RecipeStep> matches = new java.util.ArrayList<>();
            for (RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) matches.add(r);
            }
            return matches;
        };

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(panCast, 1);
        stock.put(enderDust, 4);

        BlockPos3 smPos = new BlockPos3(0, 64, 0);
        List<WorldStation> stations = Arrays.asList(
                WorldStation.ticSmeltery(smPos),
                WorldStation.ticCastingTable(
                        new BlockPos3(0, 64, 2), smPos,
                        new BlockPos3(0, 65, 2))
        );

        ProductionPlan plan = ProductionPlanner.plan(enderPearl, 4, stock, stations, src);
        assertTrue(plan.success, "Expected Ender Pearl Casting Table plan to succeed: " + plan.summary);
        assertEquals(2, plan.stages.size(), "Should plan exactly 2 stages (Melt 4x Ender Dust -> Cast 4x Ender Pearl)");
        assertEquals(RecipeStep.Kind.TIC_SMELTERY_MELT, plan.stages.get(0).recipe.kind);
        assertEquals(RecipeStep.Kind.TIC_CASTING_TABLE, plan.stages.get(1).recipe.kind);
        assertEquals(4, plan.stages.get(1).batches);
    }

    @Test
    public void testGtExtruderPreferredOverTinkersCastingTableWhenAvailable() {
        // 当基地同时拥有 GT 压模机与“匠魂冶炼炉 + 浇筑台”时，
        // 规划器必须优先选用更快捷的 GT 压模机，而非去冶炼炉化水浇筑！
        com.gtnhrts.production.recipe.ItemKey feIngot = com.gtnhrts.production.recipe.ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        com.gtnhrts.production.recipe.ItemKey headCast = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
        com.gtnhrts.production.recipe.ItemKey ironHead = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:pickaxeHead", 2, "Iron Pickaxe Head");
        com.gtnhrts.production.recipe.ItemKey flIron = com.gtnhrts.production.recipe.ItemKey.smelteryFluid("iron.molten", "Molten Iron");

        java.util.List<RecipeStep> recipes = Arrays.asList(
                new com.gtnhrts.production.recipe.RecipeStep("melt_iron", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 80,
                        java.util.Collections.singletonList(IngredientSpec.consumed(feIngot, 1)),
                        java.util.Collections.emptyList(), false, flIron, 144, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("cast_iron_head", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 60,
                        Arrays.asList(IngredientSpec.consumed(flIron, 144),
                                IngredientSpec.nonConsumedCatalyst(headCast)),
                        java.util.Collections.emptyList(), false, ironHead, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("gt_extrude_iron_head", com.gtnhrts.production.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder", 1, -1, 20,
                        Arrays.asList(IngredientSpec.consumed(feIngot, 1),
                                IngredientSpec.nonConsumedCatalyst(headCast)),
                        java.util.Collections.emptyList(), false, ironHead, 1, java.util.Collections.emptyList())
        );
        IRecipeSource src = target -> {
            java.util.List<RecipeStep> out = new java.util.ArrayList<>();
            for (RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(feIngot, 4);
        stock.put(headCast, 1);
        stock.put(flIron, 144); // 即便匠魂冶炼炉里已经存有现成的熔融铁水，GT 压模机路线依然优先胜出！

        BlockPos3 smPos = new BlockPos3(0, 64, 0);
        List<WorldStation> withExtruder = Arrays.asList(
                WorldStation.ticSmeltery(smPos),
                WorldStation.ticCastingTable(
                        new BlockPos3(0, 64, 2), smPos,
                        new BlockPos3(0, 65, 2)),
                WorldStation.gtMachine(
                        new com.gtnhrts.world.BlockPos3(4, 64, 0), "gt.recipe.extruder", "LV Extruder", 1, 270, -1)
        );
        ProductionPlan planExtruder = ProductionPlanner.plan(ironHead, 1, stock, withExtruder, src);
        assertTrue(planExtruder.success, "Expected Extruder plan to succeed");
        assertEquals(1, planExtruder.stages.size());
        assertEquals(RecipeStep.Kind.GT_MACHINE, planExtruder.stages.get(0).recipe.kind,
                "GT Extruder MUST be prioritized over Tinkers' Casting Table when present!");

        // 当没有 GT 压模机时，无缝降级回退使用匠魂浇筑台路线
        List<WorldStation> withoutExtruder = Arrays.asList(
                WorldStation.ticSmeltery(smPos),
                WorldStation.ticCastingTable(
                        new BlockPos3(0, 64, 2), smPos,
                        new BlockPos3(0, 65, 2))
        );
        ProductionPlan planCast = ProductionPlanner.plan(ironHead, 1, stock, withoutExtruder, src);
        assertTrue(planCast.success, "Expected Casting Table fallback plan to succeed");
        assertEquals(RecipeStep.Kind.TIC_CASTING_TABLE, planCast.stages.get(0).recipe.kind);
    }

    @Test
    public void testTinkersCrossbowWithCustomBowstringMaterialMultiStagePlan() {
        // 验证工具锻造台四部件弩（Crossbow）组装，并正确展开自定义弓弦材质（3x 线 + 弓弦模具）
        com.gtnhrts.production.recipe.ItemKey blankPat = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:blankPattern", 0, "Blank Pattern");
        com.gtnhrts.production.recipe.ItemKey stringItem = com.gtnhrts.production.recipe.ItemKey.of("minecraft:string", 0, "String");
        com.gtnhrts.production.recipe.ItemKey patBowstring = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:woodPattern", 23, "Bowstring Pattern");
        com.gtnhrts.production.recipe.ItemKey bowstring = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:bowstring", 0, "String Bowstring");
        com.gtnhrts.production.recipe.ItemKey limb = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:crossbowLimb", 10, "Cobalt Crossbow Limb");
        com.gtnhrts.production.recipe.ItemKey body = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:crossbowBody", 9, "Paper Crossbow Body");
        com.gtnhrts.production.recipe.ItemKey binding = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:toughBinding", 9, "Paper Tough Binding");
        com.gtnhrts.production.recipe.ItemKey crossbow = com.gtnhrts.production.recipe.ItemKey.of("TConstruct:Crossbow#tic=10,9,0,9", 0, "Cobalt Crossbow");

        List<RecipeStep> recipes = Arrays.asList(
                new com.gtnhrts.production.recipe.RecipeStep("tic_stencil:bowstring", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_STENCIL, "tconstruct:stencil_table", 0, -1, 5,
                        Collections.singletonList(IngredientSpec.consumed(blankPat, 1)),
                        Collections.emptyList(), false, patBowstring, 1, Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("tic_custom_part:23:string->bowstring", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_PART_BUILDER, "tconstruct:part_builder", 0, -1, 5,
                        Arrays.asList(IngredientSpec.nonConsumedCatalyst(patBowstring),
                                IngredientSpec.consumed(stringItem, 3)),
                        Collections.emptyList(), false, bowstring, 1, Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("tic_tool:crossbow", com.gtnhrts.production.recipe.RecipeStep.Kind.TIC_TOOL_ASSEMBLY, "tconstruct:tool_forge", 0, -1, 5,
                        Arrays.asList(
                                IngredientSpec.consumed(limb, 1),
                                IngredientSpec.consumed(body, 1),
                                IngredientSpec.consumed(bowstring, 1),
                                IngredientSpec.consumed(binding, 1)),
                        Collections.emptyList(), false, crossbow, 1, Collections.emptyList())
        );
        IRecipeSource src = target -> {
            List<RecipeStep> out = new ArrayList<>();
            for (RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(blankPat, 1);
        stock.put(stringItem, 3);
        stock.put(limb, 1);
        stock.put(body, 1);
        stock.put(binding, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.ticStencilTable(new BlockPos3(1, 64, 0)),
                WorldStation.ticPartBuilder(new BlockPos3(2, 64, 0)),
                WorldStation.ticToolForge(new BlockPos3(3, 64, 0))
        );

        ProductionPlan plan = ProductionPlanner.plan(crossbow, 1, stock, stations, src);
        assertTrue(plan.success, "Crossbow with custom BowstringMaterial must plan cleanly: " + plan.summary);
        assertEquals(3, plan.stages.size(), "Expected Stencil -> PartBuilder(Bowstring) -> ToolForge(Crossbow)");
        assertEquals(RecipeStep.Kind.TIC_STENCIL, plan.stages.get(0).recipe.kind);
        assertEquals(RecipeStep.Kind.TIC_PART_BUILDER, plan.stages.get(1).recipe.kind);
        assertEquals(RecipeStep.Kind.TIC_TOOL_ASSEMBLY, plan.stages.get(2).recipe.kind);
    }

    @Test
    void continuationUsesTheSelectedVeinIdentityEvenWhenTheListWasUnfiltered() {
        List<VeinDef> types = createSyntheticPool();
        VeinDef tin = types.get(0);
        VeinDef iron = types.get(1);
        VeinRoll unrelated = new VeinRoll(1,1,0,1,1,iron,40,0,16,0,16,1);
        VeinRoll visited = new VeinRoll(2,1,0,1,1,tin,40,0,16,0,16,1);
        VeinRoll fresh = new VeinRoll(3,1,0,1,1,createSyntheticPool().get(0),40,0,16,0,16,1);
        var accepts = GtnhOreSimulator.continuationFilter(tin, java.util.Set.of(GtnhOreSimMath.packChunkPos(2,1)));
        assertTrue(iron.matchesQuery(""));
        assertFalse(accepts.test(unrelated));
        assertFalse(accepts.test(visited));
        assertTrue(accepts.test(fresh));
    }

    private static List<VeinDef> createSyntheticPool() {
        return Arrays.asList(
                new VeinDef("ore.mix.tin", "Tin Vein", 40, 120, 50, 5, 24,
                        824, "Cassiterite", 0xDCDCDC, 824, "Cassiterite", 0xDCDCDC,
                        57, "Tin", 0xCCCCCC, 805, "Asbestos", 0xE6E6E6),
                new VeinDef("ore.mix.iron", "Iron Vein", 10, 40, 120, 4, 24,
                        870, "Brown Limonite", 0xC86400, 871, "Yellow Limonite", 0xC8C800,
                        917, "Banded Iron", 0x915A5A, 872, "Malachite", 0x055F05),
                new VeinDef("ore.mix.copper", "Copper Vein", 10, 30, 80, 4, 24,
                        855, "Chalcopyrite", 0xA07828, 32, "Iron", 0xC8C8C8,
                        856, "Pyrite", 0x967828, 35, "Copper", 0xFF6400),
                new VeinDef("ore.mix.diamond", "Diamond Vein", 5, 20, 40, 6, 16,
                        865, "Graphite", 0x808080, 865, "Graphite", 0x808080,
                        500, "Diamond", 0xC8FFFF, 535, "Coal", 0x464646)
        );
    }
}
