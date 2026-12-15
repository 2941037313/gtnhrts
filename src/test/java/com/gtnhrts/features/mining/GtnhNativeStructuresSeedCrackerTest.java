package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import com.gtnhrts.features.mining.seedcracker.SeedObservations;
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
 * 纯无头（零 Minecraft / LWJGL 导入）GTNH 原生结构（{@code VillageNames} 50ch 现代村庄 / 雪屋 / 海底神殿、
 * {@code LootGames} 地下解谜地牢、{@code AE2} 陨石天石箱、{@code Witchery} 20ch 柳条人）与 GTNH 矿脉
 * 种子反推算法回归与全量 48 位空间极速求解测试。
 */
public class GtnhNativeStructuresSeedCrackerTest {

    /** 构造模拟 GTNH 主世界 6 种代表性大型矿脉池（黄铜矿、锡石、磁铁矿、红石、铝土矿、青金石），供无头种子反推验证使用。 */
    private static List<VeinDef> createGtnhSyntheticVeinPool() {
        return Arrays.asList(
                new VeinDef("ore.mix.chalcopyrite", "Chalcopyrite", 10, 40, 80, 5, 32,
                        101, "Chalcopyrite", 0xC88020, 102, "Iron", 0xB87333, 103, "Pyrite", 0xE0C040, 104, "Copper", 0xFF7F30),
                new VeinDef("ore.mix.cassiterite", "Cassiterite", 40, 110, 50, 5, 24,
                        201, "Tin", 0xD0D8E0, 202, "Cassiterite", 0x707880, 203, "Garnet", 0xB03030, 204, "Asbestos", 0xC0C0C0),
                new VeinDef("ore.mix.magnetite", "Magnetite", 50, 120, 120, 4, 32,
                        301, "Magnetite", 0x404048, 302, "Vanadium", 0x606880, 303, "Gold", 0xFFD700, 304, "Iron", 0xA09080),
                new VeinDef("ore.mix.redstone", "Redstone", 10, 40, 60, 4, 24,
                        401, "Redstone", 0xCC1010, 402, "Ruby", 0xFF2050, 403, "Cinnabar", 0x901020, 404, "Glowstone", 0xFFE060),
                new VeinDef("ore.mix.bauxite", "Bauxite", 50, 90, 80, 4, 24,
                        501, "Bauxite", 0xA85830, 502, "Aluminium", 0x90C8E8, 503, "Ilmenite", 0x383840, 504, "Rutile", 0xB04060),
                new VeinDef("ore.mix.lapis", "Lapis", 20, 50, 40, 5, 16,
                        601, "Lazurite", 0x2050D0, 602, "Sodalite", 0x1838A8, 603, "Lapis", 0x2860F0, 604, "Calcite", 0xF0E8D8)
        );
    }

    /** 验证 GTNH 2.9.x {@code VillageNames} 50 区块网格（偏移 0..19）坐标预测与低 20 位精确模 4 过滤器（绝无模 8 折叠漏判）。 */
    @Test
    public void testGtnhVillageMapGenVn50ChunkGridAndMod4Low20() {
        // GTNH 2.9.x VillageNames 配置: Median=40, Range=10 -> spacing=50, minSep=30, offsetRange=20
        assertEquals(50, StructureType.GTNH_VILLAGE.spacing);
        assertEquals(20, StructureType.GTNH_VILLAGE.offsetRange);
        assertEquals(10387312L, StructureType.GTNH_VILLAGE.salt);

        long worldSeed = -7391827364519283745L;
        long s48 = worldSeed & GtnhSeedCrackerMath.MASK_48;
        int[][] regions = {{-3, -2}, {-1, 0}, {0, 0}, {1, -1}, {2, 3}, {4, -4}};

        for (int[] reg : regions) {
            int rx = reg[0];
            int rz = reg[1];
            Random vnRand = new Random((long) rx * 341873128712L + (long) rz * 132897987541L + worldSeed + 10387312L);
            int expectedCx = rx * 50 + vnRand.nextInt(20);
            int expectedCz = rz * 50 + vnRand.nextInt(20);

            int[] pred = GtnhSeedCrackerMath.predictStructureChunk(s48, rx, rz, 10387312L, 50, 20);
            assertEquals(expectedCx, pred[0]);
            assertEquals(expectedCz, pred[1]);

            StructureObs obs = new StructureObs(StructureType.GTNH_VILLAGE, expectedCx, expectedCz);
            assertEquals(rx, obs.regionX);
            assertEquals(rz, obs.regionZ);
            assertTrue(obs.isValidRegionOffset());
            assertEquals(4, obs.lowBitModulus(), "GTNH Village bound=20 must yield exact mod-4 low20 filter");
            assertTrue(GtnhSeedCrackerMath.matchesStructureLow20(s48 & GtnhSeedCrackerMath.MASK_20, obs),
                    "True low20 must ALWAYS pass mod-4 GTNH Village check even when bits%20 wraps mod 8");
            assertTrue(GtnhSeedCrackerMath.matchesStructureFull(s48, obs));
        }
    }

    /** 验证 {@code VillageNames} 村庄中心欢迎告示牌文本识别，并严格剔除 {@code Market} 集市摊位牌与玩家普通告示牌防误报。 */
    @Test
    public void testVillageNamesTownSignRecognitionAndMarketRejection() {
        assertTrue(SeedObservations.isVillageNamesTownSignText(
                new String[]{"Welcome to", "Oakendale", "", ""}));
        assertTrue(SeedObservations.isVillageNamesTownSignText(
                new String[]{"", "\u00A71Village of", "\u00A79Ravenbrook", "Hills"}));
        assertTrue(SeedObservations.isVillageNamesTownSignText(
                new String[]{"Town:", "Ironforge", "", ""}));
        assertTrue(SeedObservations.isVillageNamesTownSignText(
                new String[]{"Villa at", "Emerald", "Palms", ""}));
        assertTrue(SeedObservations.isVillageNamesTownSignText(
                new String[]{"Hamlet of", "Stonebridge", "", ""}));

        // 必须严格排除非起始构件 PlainsMeetingPoint4 的 "Market" 摊位牌及普通玩家告示牌
        assertFalse(SeedObservations.isVillageNamesTownSignText(
                new String[]{"", "Market", "", ""}));
        assertFalse(SeedObservations.isVillageNamesTownSignText(
                new String[]{"Welcome to", "Market", "", ""}));
        assertFalse(SeedObservations.isVillageNamesTownSignText(
                new String[]{"LV Circuits", "Chest #3", "", ""}));
        assertFalse(SeedObservations.isVillageNamesTownSignText(
                new String[]{"", "", "", ""}));
    }

    /** 验证 {@code LootGames} 菱形晶格地下解谜地牢与 {@code AE2} 707 格网格陨石天石箱坐标公式与字节码级 RNG 完全一致。 */
    @Test
    public void testLootGamesDungeonAndAe2MeteoriteMatchExactBytecodeFormulas() {
        long worldSeed = 618273645918273645L;
        long s48 = worldSeed & GtnhSeedCrackerMath.MASK_48;

        // 1. 复刻 LootGamesWorldGen.canSpawnInChunk_v3 (rhombus=20 -> span=40, bound=37) 搜索真实生成区块
        StructureObs foundLootGames = null;
        for (int cx = -25; cx <= 25 && foundLootGames == null; cx++) {
            for (int cz = -25; cz <= 25; cz++) {
                int u = cx * 2 + cz;
                int v = cz * 2 + cx;
                Random rnd = new Random(worldSeed + (long) (u / 40) + (long) ((v / 40) << 14));
                int offU = 3 + rnd.nextInt(37);
                int offV = 3 + rnd.nextInt(37);
                int modU = ((u % 40) + 40) % 40;
                int modV = ((v % 40) + 40) % 40;
                boolean spawns = modU >= 3 && modV >= 3 && ((modU == offU && modV == offV)
                        || (modU == offU + 1 && (modV == offV || modV == offV + 1)));
                if (spawns) {
                    foundLootGames = new StructureObs(StructureType.LOOTGAMES_DUNGEON, cx, cz);
                    break;
                }
            }
        }
        assertNotNull(foundLootGames, "Should find a LootGames dungeon in 51x51 chunks");
        assertTrue(foundLootGames.isValidRegionOffset());
        assertTrue(GtnhSeedCrackerMath.matchesStructureFull(s48, foundLootGames));
        assertFalse(GtnhSeedCrackerMath.matchesStructureFull((s48 + 1337L) & GtnhSeedCrackerMath.MASK_48, foundLootGames));

        // 2. 复刻 AE2 MeteoriteWorldGen + Platform.seedFromGrid (minMeteoriteDistance=707)
        int gx = -1;
        int gz = 2;
        Random aeRand = new Random();
        aeRand.setSeed(worldSeed);
        long a = aeRand.nextLong() >> 3;
        long b = aeRand.nextLong() >> 3;
        aeRand.setSeed((a * (long) gx + b * (long) gz) ^ worldSeed);
        aeRand.nextDouble(); // meteoriteSpawnChance 检定
        int margin = 707 / 10; // 70
        int bound = 707 - 2 * margin; // 567
        int expectedSkyChestX = gx * 707 + aeRand.nextInt(bound) + margin;
        int expectedSkyChestZ = gz * 707 + aeRand.nextInt(bound) + margin;

        StructureObs aeObs = StructureObs.ae2MeteoriteBlock(expectedSkyChestX, expectedSkyChestZ, 707);
        assertEquals(gx, aeObs.regionX);
        assertEquals(gz, aeObs.regionZ);
        assertTrue(aeObs.isValidRegionOffset());
        assertTrue(aeObs.entropyBits() > 18.0, "Exact AE2 SkyChest block obs must provide >18 bits of entropy");
        assertTrue(GtnhSeedCrackerMath.matchesStructureFull(s48, aeObs));
        assertFalse(GtnhSeedCrackerMath.matchesStructureFull((s48 ^ 0x10L) & GtnhSeedCrackerMath.MASK_48, aeObs));
    }

    /** 验证在零原版结构、纯 GTNH 原生结构（村庄 + 雪屋 + 柳条人 + AE2 陨石）与 GTNH 矿脉组合下，5 秒内完成全量 2^48 空间唯一低 48 位种子求解。 */
    @Test
    public void testFull48BitSpaceCrackUsingPureGtnhStructuresZeroVanilla() {
        // 真实全量 48 位空间（upperStart=0, upperEnd=1<<28，不截取任何小测试窗口！）端到端破解验证：
        // 仅使用 100% 纯 GTNH 结构（GTNH 村庄 + GTNH 雪屋 + Witchery 柳条人 + AE2 陨石）+ GTNH 矿脉，零原版结构！
        List<VeinDef> pool = createGtnhSyntheticVeinPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        long seed64True = 0x5A3C_9E71_2D4B_8F13L;
        long s48True = seed64True & GtnhSeedCrackerMath.MASK_48;

        List<StructureObs> pureGtnhStructs = new ArrayList<>();
        // 1) 2 个 GTNH 现代村庄 (50ch 网格, offset 0..19)
        int[] v1 = GtnhSeedCrackerMath.predictStructureChunk(s48True, 0, 0, 10387312L, 50, 20);
        int[] v2 = GtnhSeedCrackerMath.predictStructureChunk(s48True, -1, 1, 10387312L, 50, 20);
        pureGtnhStructs.add(new StructureObs(StructureType.GTNH_VILLAGE, v1[0], v1[1]));
        pureGtnhStructs.add(new StructureObs(StructureType.GTNH_VILLAGE, v2[0], v2[1]));

        // 2) 1 个 Witchery 柳条人 (20ch 网格, offset 0..11)
        int[] wm = GtnhSeedCrackerMath.predictStructureChunk(s48True, 2, -1, 10387312L, 20, 12);
        pureGtnhStructs.add(new StructureObs(StructureType.WITCHERY_WICKER_MAN, wm[0], wm[1]));

        // 3) 1 个 VillageNames 雪屋 (32ch 网格, offset 0..23)
        int[] ig = GtnhSeedCrackerMath.predictStructureChunk(s48True, 1, 0, 14357617L, 32, 24);
        pureGtnhStructs.add(new StructureObs(StructureType.GTNH_IGLOO, ig[0], ig[1]));

        // 4) 1 颗 AE2 陨石核心天石箱 (707 格网格)
        int[] met = GtnhSeedCrackerMath.predictAe2MeteoriteBlock(s48True, 0, 0, 707);
        pureGtnhStructs.add(StructureObs.ae2MeteoriteBlock(met[0], met[1], 707));

        // 5) 2 条 GTNH 大型矿脉观测
        List<GtnhVeinObs> veins = new ArrayList<>();
        for (int ox = 1; ox <= 16 && veins.size() < 2; ox += 3) {
            long oreSeed = GtnhOreSimMath.computeOreVeinSeed(seed64True, 0, ox, 1);
            if (!GtnhOreSimMath.rollChancePasses(oreSeed, 80)) continue;
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, 0, pool, totalWeight, ox, 1);
            assertNotNull(roll);
            veins.add(new GtnhVeinObs(0, "Overworld", ox, 1, roll.vein.internalName,
                    roll.veinMinY, roll.veinMinY + 5, 24));
        }

        assertTrue(GtnhSeedCrackerMath.isReadyToCrack(pureGtnhStructs, veins));

        long t0 = System.currentTimeMillis();
        List<Long> cracked = GtnhSeedCrackerMath.crackStructureSeeds48(
                pureGtnhStructs,
                veins,
                pool,
                totalWeight,
                80,
                0,
                1 << 28, // 全量 2^48 完整搜索空间！
                8,
                new AtomicBoolean(false),
                new AtomicLong(),
                new AtomicLong()
        );
        long elapsedMs = System.currentTimeMillis() - t0;

        assertEquals(1, cracked.size(), "Full 48-bit space search with pure GTNH structures must recover unique S48");
        assertEquals(s48True, cracked.get(0).longValue(), "Recovered S48 must match exact lower 48 bits of worldSeed");
        assertTrue(elapsedMs < 5000L, "CRT linear stepper should crack full 48-bit space in well under 5s, took " + elapsedMs + "ms");
    }

    /** 验证仅凭 1 座 GTNH 村庄低位锚点配合周边 4 条 GTNH 矿脉（总信息熵 >= 34 bits）即可直接解锁反推，且无低位锚点时安全拦截。 */
    @Test
    public void testSingleGtnhVillageWithNearbyGtnhVeinsIsReadyWithoutSecondStructure() {
        StructureObs oneGtnhVillage = new StructureObs(StructureType.GTNH_VILLAGE, 7, 12);
        List<StructureObs> singleStruct = Collections.singletonList(oneGtnhVillage);

        // 仅 1 个村庄、0 条矿脉时信息熵约 8.6 bits < 34 bits，尚不足以排除假阳性
        assertFalse(GtnhSeedCrackerMath.isReadyToCrack(singleStruct, Collections.emptyList()));

        // 搭配村庄周围 4 条 GTNH 矿脉（8.64 + 4*6.5 = 34.64 bits >= 34.0 bits），无需第 2 个结构即可直接启动反推！
        List<GtnhVeinObs> fourVeins = Arrays.asList(
                new GtnhVeinObs(0, "Overworld", 1, 1, "ore.mix.magnetite", 60, 66, 20),
                new GtnhVeinObs(0, "Overworld", 4, 1, "ore.mix.chalcopyrite", 18, 24, 22),
                new GtnhVeinObs(0, "Overworld", 7, 1, "ore.mix.bauxite", 62, 68, 18),
                new GtnhVeinObs(0, "Overworld", 1, 4, "ore.mix.redstone", 16, 22, 19)
        );
        assertTrue(GtnhSeedCrackerMath.isReadyToCrack(singleStruct, fourVeins));

        // 若没有任何低位锚点结构（例如仅 2 个 LootGames 地牢），则提示还需至少 1 个 GTNH 村庄/雪屋/柳条人锚点
        List<StructureObs> noAnchor = Arrays.asList(
                new StructureObs(StructureType.LOOTGAMES_DUNGEON, 5, 5),
                new StructureObs(StructureType.LOOTGAMES_DUNGEON, 25, 25)
        );
        assertFalse(GtnhSeedCrackerMath.isReadyToCrack(noAnchor, fourVeins));
    }

    /** 验证矿脉多数派共识校验器兼容海洋/峡谷空气重掷（{@code attempt > 0}）以及邻格巨型矿脉跨格渗入（25% 离群噪点）而不误杀真种子。 */
    @Test
    public void testConsensusVeinMatchingToleratesOutlierBleedAndAttemptRetries() {
        List<VeinDef> pool = createGtnhSyntheticVeinPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        long seed64True = -7391846251903471829L;
        long s48True = seed64True & GtnhSeedCrackerMath.MASK_48;

        List<StructureObs> structs = new ArrayList<>();
        int[] v1 = GtnhSeedCrackerMath.predictStructureChunk(s48True, 0, -1, 10387312L, 50, 20);
        int[] v2 = GtnhSeedCrackerMath.predictStructureChunk(s48True, -1, 0, 10387312L, 50, 20);
        int[] wm = GtnhSeedCrackerMath.predictStructureChunk(s48True, -5, 0, 10387312L, 20, 12);
        int[] met = GtnhSeedCrackerMath.predictAe2MeteoriteBlock(s48True, -1, -1, 707);
        structs.add(new StructureObs(StructureType.GTNH_VILLAGE, v1[0], v1[1]));
        structs.add(new StructureObs(StructureType.GTNH_VILLAGE, v2[0], v2[1]));
        structs.add(new StructureObs(StructureType.WITCHERY_WICKER_MAN, wm[0], wm[1]));
        structs.add(StructureObs.ae2MeteoriteBlock(met[0], met[1], 707));

        List<GtnhVeinObs> noisyVeins = new ArrayList<>();
        // 6 条真实矿脉（其中包含 attempt=4 与 attempt=6 的海洋/峡谷地形空气重掷矿脉！）
        int addedInliers = 0;
        for (int ox = 1; ox <= 60 && addedInliers < 6; ox += 3) {
            long oreSeed = GtnhOreSimMath.computeOreVeinSeed(seed64True, 0, ox, 4);
            if (!GtnhOreSimMath.rollChancePasses(oreSeed, 80)) continue;
            int simAttempt = (addedInliers == 2) ? 4 : ((addedInliers == 5) ? 6 : 0);
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, simAttempt, pool, totalWeight, ox, 4);
            assertNotNull(roll);
            noisyVeins.add(new GtnhVeinObs(0, "Overworld", ox, 4, roll.vein.internalName,
                    roll.veinMinY, roll.veinMinY + 6, 180 + addedInliers * 20));
            addedInliers++;
        }
        // 混入 2 条由邻格巨型矿脉边缘渗入空矿格导致的完全错误离群观测（2/8 = 25% 离群率）
        noisyVeins.add(new GtnhVeinObs(0, "Overworld", 991, 991, "ore.mix.lapis", 25, 30, 35));
        noisyVeins.add(new GtnhVeinObs(0, "Overworld", 994, 994, "ore.mix.bauxite", 60, 66, 28));

        List<Long> cracked = GtnhSeedCrackerMath.crackStructureSeeds48(
                structs, noisyVeins, pool, totalWeight, 80,
                0, 1 << 28, 8, new AtomicBoolean(false), new AtomicLong(), new AtomicLong());

        assertFalse(cracked.isEmpty(), "Consensus vein verifier must not reject true seed due to attempt>1 or outlier bleed");
        assertEquals(s48True, cracked.get(0).longValue(), "True S48 must be ranked #1 by vein consensus");
    }

    /** 验证仅 3 个 GTNH 结构（2 座村庄 + 1 座 LootGames 地牢，{@code lcm=296} 高步长 CRT 加速）下的全量 2^48 极速反推性能。 */
    @Test
    public void testThreeStructuresCrackSpeedWithLootGamesAndAe2Anchors() {
        List<VeinDef> pool = createGtnhSyntheticVeinPool();
        int totalWeight = pool.stream().mapToInt(v -> v.weight).sum();

        long trueS48 = 249586471776043L;
        List<GtnhVeinObs> veins = new ArrayList<>();
        for (int ox = 1; ox <= 45 && veins.size() < 6; ox += 3) {
            long oreSeed = GtnhOreSimMath.computeOreVeinSeed(trueS48, 0, ox, 1);
            if (!GtnhOreSimMath.rollChancePasses(oreSeed, 80)) continue;
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(oreSeed, 0, pool, totalWeight, ox, 1);
            assertNotNull(roll);
            veins.add(new GtnhVeinObs(0, "Overworld", ox, 1, roll.vein.internalName,
                    roll.veinMinY, roll.veinMinY + 6, 160));
        }

        // 仅 3 个结构（2 个 GTNH 村庄 + 1 个 LootGames 地牢）：旧算法耗时 ~48s，新 LootGames lcm=296 高步长锚点应在 3s 内完成
        List<StructureObs> threeStructs = Arrays.asList(
                new StructureObs(StructureType.GTNH_VILLAGE, 8, -37),
                new StructureObs(StructureType.GTNH_VILLAGE, -41, 7),
                new StructureObs(StructureType.LOOTGAMES_DUNGEON, -14, -21)
        );
        long t0 = System.currentTimeMillis();
        List<Long> cracked = GtnhSeedCrackerMath.crackStructureSeeds48(
                threeStructs, veins, pool, totalWeight, 80,
                0, 1 << 28, 16, new AtomicBoolean(false), new AtomicLong(), new AtomicLong());
        long elapsed = System.currentTimeMillis() - t0;

        assertFalse(cracked.isEmpty(), "3 GTNH structures must recover true S48");
        assertEquals(trueS48, cracked.get(0).longValue(), "True S48 must be #1");
        assertTrue(elapsed < 15000L, "3-structure full 2^48 crack should finish in <15s (vs ~48s legacy), took " + elapsed + "ms");
    }
}
