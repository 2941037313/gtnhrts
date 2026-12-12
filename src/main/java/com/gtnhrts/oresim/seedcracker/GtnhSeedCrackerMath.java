package com.gtnhrts.oresim.seedcracker;

import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.oresim.seedcracker.SeedObservations.GeneratorKind;
import com.gtnhrts.oresim.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;
import java.util.stream.IntStream;

/**
 * 纯无头（Headless）GTNH 2.9.x + Minecraft 1.7.10 种子反推（SeedCracker）数学求解器。
 *
 * <p>无需依赖原版神殿，原生支持全套 GTNH 世界结构与 GTNH 大型矿脉：
 * <ol>
 *   <li><b>阶段 1（广义 2 的幂低 20 位同余筛）</b>：支持任意偶数 {@code offsetRange} 的均匀网格结构——
 *       包括 GTNH {@code MapGenVillageVN} 现代村庄（50 区块网格，{@code bound=20=4*5}，提供 4 bit 低位约束）、
 *       {@code Witchery} 柳条人（20 区块网格，{@code bound=12=4*3}，提供 4 bit 低位约束）、
 *       {@code VillageNames} 雪屋（32 区块网格，{@code bound=24=8*3}，提供 6 bit 低位约束）等。</li>
 *   <li><b>阶段 2（锚点结构 CRT 线性步进 + 无除法 Granlund-Montgomery 校验）</b>：
 *       固定 {@code low20} 后利用中国剩余定理（CRT）直接步进锚点结构的 {@code state1} 与线性增量 {@code state2}，
 *       结合 {@code INV_LCG_MULT = 0xDFE05BCB1365L} 一步逆推 {@code S48}，并同时校验
 *       {@code LootGames} 地下解谜地牢、{@code AE2} 陨石天石箱、{@code VillageNames} 海底神殿以及
 *       <b>GTNH 大型矿脉</b>（{@code Fnv1a64 + XSTR} 严格仅依赖低 48 位 {@code S48}），实现 15x~30x 加速！</li>
 *   <li><b>阶段 3（高 16 位群系/油田提升）</b>：对幸存的 {@code S48} 遍历 65,536 种高 16 位扩展还原 64 位种子；
 *       即使在 RWG / BOP 等模组世界类型下，破解出的 {@code S48} 也已可 100% 精确解锁全部维度的 GTNH 矿脉雷达！</li>
 * </ol>
 */
public final class GtnhSeedCrackerMath {
    public static final long LCG_MULT = 0x5DEECE66DL;
    /** {@code 0x5DEECE66DL} 在 {@code mod 2^48} 环上的精确乘法逆元。 */
    public static final long INV_LCG_MULT = 0xDFE05BCB1365L;
    public static final long LCG_ADD = 0xBL;
    public static final long MASK_48 = (1L << 48) - 1L;
    public static final long MASK_20 = (1L << 20) - 1L;

    /** 预计算的多步合并 LCG 转移常量（消除 AE2 陨石等结构的串行依赖链，支持 CPU 指令级并行与一步跳转）。 */
    private static final long LCG_MULT_2 = (LCG_MULT * LCG_MULT) & MASK_48;
    private static final long LCG_ADD_2 = (LCG_ADD * LCG_MULT + LCG_ADD) & MASK_48;
    private static final long LCG_MULT_3 = (LCG_MULT_2 * LCG_MULT) & MASK_48;
    private static final long LCG_ADD_3 = (LCG_ADD_2 * LCG_MULT + LCG_ADD) & MASK_48;
    private static final long LCG_MULT_4 = (LCG_MULT_3 * LCG_MULT) & MASK_48;
    private static final long LCG_ADD_4 = (LCG_ADD_3 * LCG_MULT + LCG_ADD) & MASK_48;
    private static final long INV_LCG_MULT_3 = (((INV_LCG_MULT * INV_LCG_MULT) & MASK_48) * INV_LCG_MULT) & MASK_48;

    /** MapGenStructure / MapGenVillageVN / WitcheryWorldGenerator 区域坐标随机盐乘数常量。 */
    public static final long REGION_X_MULT = 341873128712L;
    public static final long REGION_Z_MULT = 132897987541L;

    /** 32 位无符号 Granlund-Montgomery 整除性判定常量（零硬件除法测试 % 3, % 5, % 37, % 567）。 */
    private static final int INV3_32 = 0xAAAAAAAB;
    private static final int MAX_Q3_UNSIGNED_SHIFTED = (Integer.MAX_VALUE / 3) ^ Integer.MIN_VALUE;
    private static final int INV5_32 = 0xCCCCCCCD;
    private static final int MAX_Q5_UNSIGNED_SHIFTED = (Integer.MAX_VALUE / 5) ^ Integer.MIN_VALUE;
    private static final int INV37_32 = 0x914C1BAD;
    private static final int MAX_Q37_UNSIGNED_SHIFTED = (Integer.MAX_VALUE / 37) ^ Integer.MIN_VALUE;
    private static final int INV567_32 = 0xA3715387;
    private static final int MAX_Q567_UNSIGNED_SHIFTED = (Integer.MAX_VALUE / 567) ^ Integer.MIN_VALUE;

    private GtnhSeedCrackerMath() {}

    /**
     * 给定 48 位结构种子，计算均匀分布网格结构（如 GTNH {@code MapGenVillageVN}、{@code VNMapGenIgloo}、
     * {@code Witchery} 或原版 {@code MapGenScatteredFeature}）在区域 {@code (regionX, regionZ)} 内生成的精确区块坐标。
     */
    public static int[] predictStructureChunk(long structureSeed48, int regionX, int regionZ,
                                              long salt, int spacing, int offsetRange) {
        long seed = (long) regionX * REGION_X_MULT
                + (long) regionZ * REGION_Z_MULT
                + (structureSeed48 & MASK_48)
                + salt;
        long state = (seed ^ LCG_MULT) & MASK_48;

        int[] res = new int[2];
        long st1 = nextIntState(state, offsetRange, res, 0);
        nextIntState(st1, offsetRange, res, 1);
        res[0] = regionX * spacing + res[0];
        res[1] = regionZ * spacing + res[1];
        return res;
    }

    /** 给定 48 位种子，计算三角分布网格结构（如 GTNH {@code StructureOceanMonument}）在区域内的生成区块坐标。 */
    public static int[] predictTriangularStructureChunk(long structureSeed48, int regionX, int regionZ,
                                                        long salt, int spacing, int offsetRange) {
        long seed = (long) regionX * REGION_X_MULT
                + (long) regionZ * REGION_Z_MULT
                + (structureSeed48 & MASK_48)
                + salt;
        long state = (seed ^ LCG_MULT) & MASK_48;
        int[] tmp = new int[4];
        state = nextIntState(state, offsetRange, tmp, 0);
        state = nextIntState(state, offsetRange, tmp, 1);
        state = nextIntState(state, offsetRange, tmp, 2);
        nextIntState(state, offsetRange, tmp, 3);
        return new int[]{
                regionX * spacing + (tmp[0] + tmp[1]) / 2,
                regionZ * spacing + (tmp[2] + tmp[3]) / 2
        };
    }

    /** 给定 48 位种子，复刻 GTNH {@code AE2 MeteoriteWorldGen} 计算网格 {@code (gx, gz)} 内天石箱精确方块坐标。 */
    public static int[] predictAe2MeteoriteBlock(long structureSeed48, int gx, int gz, int minMeteoriteDistance) {
        int gridSize = Math.max(80, minMeteoriteDistance);
        int margin = Math.max(1, gridSize / 10);
        int bound = Math.max(1, gridSize - 2 * margin);

        long s48 = structureSeed48 & MASK_48;
        long state = (s48 ^ LCG_MULT) & MASK_48;
        long[] stBox = {state};
        long a = nextLongState(stBox) >> 3;
        long b = nextLongState(stBox) >> 3;
        long gridSeed = ((a * (long) gx + b * (long) gz) ^ s48);
        state = (gridSeed ^ LCG_MULT) & MASK_48;

        // MeteoriteWorldGen 对当前维度执行一次 rand.nextDouble()（推进 2 步 LCG）
        state = (state * LCG_MULT + LCG_ADD) & MASK_48;
        state = (state * LCG_MULT + LCG_ADD) & MASK_48;

        int[] offs = new int[2];
        state = nextIntState(state, bound, offs, 0);
        nextIntState(state, bound, offs, 1);
        return new int[]{
                gx * gridSize + margin + offs[0],
                gz * gridSize + margin + offs[1]
        };
    }

    /** 无对象分配复现 {@code java.util.Random.nextLong()} 的两步 48 位 LCG 状态推进与有符号高低 32 位拼接。 */
    private static long nextLongState(long[] stBox) {
        long s1 = (stBox[0] * LCG_MULT + LCG_ADD) & MASK_48;
        int hi = (int) (s1 >>> 16);
        long s2 = (s1 * LCG_MULT + LCG_ADD) & MASK_48;
        int lo = (int) (s2 >>> 16);
        stBox[0] = s2;
        return (((long) hi) << 32) + (long) lo;
    }

    /** 精确复现非 2 的幂上限（如 20、24、37、567）下的 {@code java.util.Random.nextInt(int bound)}。 */
    private static long nextIntState(long state, int bound, int[] outVal, int idx) {
        if ((bound & -bound) == bound) {
            state = (state * LCG_MULT + LCG_ADD) & MASK_48;
            outVal[idx] = (int) ((bound * (state >>> 17)) >> 31);
            return state;
        }
        while (true) {
            state = (state * LCG_MULT + LCG_ADD) & MASK_48;
            int bits = (int) (state >>> 17);
            int val = bits % bound;
            if (bits - val + (bound - 1) >= 0) {
                outVal[idx] = val;
                return state;
            }
        }
    }

    /** 基于单元素状态槽 {@code stBox[0]} 的原地无堆分配 {@code Random.nextInt(bound)} 快速实现。 */
    private static int nextIntFast(long[] stBox, int bound) {
        long state = stBox[0];
        if ((bound & -bound) == bound) {
            state = (state * LCG_MULT + LCG_ADD) & MASK_48;
            stBox[0] = state;
            return (int) ((bound * (state >>> 17)) >> 31);
        }
        while (true) {
            state = (state * LCG_MULT + LCG_ADD) & MASK_48;
            int bits = (int) (state >>> 17);
            int val = bits % bound;
            if (bits - val + (bound - 1) >= 0) {
                stBox[0] = state;
                return val;
            }
        }
    }

    /** 快速校验一个完整 48 位结构种子是否匹配单条 GTNH / 1.7.10 结构观测记录。 */
    public static boolean matchesStructureFull(long s48, StructureObs obs) {
        GeneratorKind kind = obs.type.kind;
        if (kind == GeneratorKind.MAPGEN_UNIFORM) {
            long seed = (long) obs.regionX * REGION_X_MULT
                    + (long) obs.regionZ * REGION_Z_MULT
                    + s48
                    + obs.type.salt;
            long state = (seed ^ LCG_MULT) & MASK_48;
            int bound = obs.offsetRange;

            int valX;
            if ((bound & -bound) == bound) {
                state = (state * LCG_MULT + LCG_ADD) & MASK_48;
                valX = (int) ((bound * (state >>> 17)) >> 31);
            } else {
                while (true) {
                    state = (state * LCG_MULT + LCG_ADD) & MASK_48;
                    int bits = (int) (state >>> 17);
                    valX = bits % bound;
                    if (bits - valX + (bound - 1) >= 0) break;
                }
            }
            if (valX != obs.offsetX) return false;

            int valZ;
            if ((bound & -bound) == bound) {
                state = (state * LCG_MULT + LCG_ADD) & MASK_48;
                valZ = (int) ((bound * (state >>> 17)) >> 31);
            } else {
                while (true) {
                    state = (state * LCG_MULT + LCG_ADD) & MASK_48;
                    int bits = (int) (state >>> 17);
                    valZ = bits % bound;
                    if (bits - valZ + (bound - 1) >= 0) break;
                }
            }
            return valZ == obs.offsetZ;
        }

        if (kind == GeneratorKind.MAPGEN_TRIANGULAR) {
            long seed = (long) obs.regionX * REGION_X_MULT
                    + (long) obs.regionZ * REGION_Z_MULT
                    + s48
                    + obs.type.salt;
            long[] st = {(seed ^ LCG_MULT) & MASK_48};
            int bound = obs.offsetRange;
            int ox = (nextIntFast(st, bound) + nextIntFast(st, bound)) >>> 1;
            if (ox != obs.offsetX) return false;
            int oz = (nextIntFast(st, bound) + nextIntFast(st, bound)) >>> 1;
            return oz == obs.offsetZ;
        }

        if (kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
            // 严格对齐 LootGamesWorldGen.canSpawnInChunk_v3 字节码（32 位 ishl << 14 后 i2l）
            long seed = s48 + (long) obs.regionX + (long) (obs.regionZ << 14);
            long[] st = {(seed ^ LCG_MULT) & MASK_48};
            int bound = obs.offsetRange;
            int offU = 3 + nextIntFast(st, bound);
            int modU = obs.offsetX;
            if (modU != offU && modU != offU + 1) return false;
            int offV = 3 + nextIntFast(st, bound);
            int modV = obs.offsetZ;
            return (modU == offU && modV == offV)
                    || (modU == offU + 1 && (modV == offV || modV == offV + 1));
        }

        if (kind == GeneratorKind.AE2_METEORITE_GRID) {
            if (obs.hasExactBlockPos) {
                return matchesAe2MeteoriteFast(s48, obs.regionX, obs.regionZ, obs.spacing, true, obs.blockX, obs.blockZ);
            }
            return matchesAe2MeteoriteFast(s48, obs.regionX, obs.regionZ, obs.spacing, false, obs.chunkX, obs.chunkZ);
        }

        return true;
    }

    /**
     * 零堆内存分配、指令级并行（ILP）加速的 AE2 陨石天石箱快速校验：
     * 通过 {@code M1..M4} 并行展开 4 步网格哈希并在 {@code bound=567} 下使用 {@code INV567_32} 免除硬件除法。
     */
    private static boolean matchesAe2MeteoriteFast(long s48, int gx, int gz, int spacing,
                                                   boolean hasExactBlock, int targetX, int targetZ) {
        int gridSize = Math.max(80, spacing);
        int margin = Math.max(1, gridSize / 10);
        int bound = Math.max(1, gridSize - 2 * margin);

        long gridSeed;
        if (gx == 0 && gz == 0) {
            gridSeed = s48;
        } else {
            long st0 = (s48 ^ LCG_MULT) & MASK_48;
            long s1 = (st0 * LCG_MULT + LCG_ADD) & MASK_48;
            long s2 = (st0 * LCG_MULT_2 + LCG_ADD_2) & MASK_48;
            long s3 = (st0 * LCG_MULT_3 + LCG_ADD_3) & MASK_48;
            long s4 = (st0 * LCG_MULT_4 + LCG_ADD_4) & MASK_48;
            long a = ((((long) (int) (s1 >>> 16)) << 32) + (long) (int) (s2 >>> 16)) >> 3;
            long b = ((((long) (int) (s3 >>> 16)) << 32) + (long) (int) (s4 >>> 16)) >> 3;
            gridSeed = ((a * (long) gx + b * (long) gz) ^ s48);
        }

        long stPreX = (((gridSeed ^ LCG_MULT) & MASK_48) * LCG_MULT_2 + LCG_ADD_2) & MASK_48;
        if (hasExactBlock && bound == 567) {
            int wantOffX = targetX - gx * gridSize - margin;
            long stX = (stPreX * LCG_MULT + LCG_ADD) & MASK_48;
            int bX = (int) (stX >>> 17);
            if (bX < 2147483000) {
                if ((((bX - wantOffX) * INV567_32) ^ Integer.MIN_VALUE) > MAX_Q567_UNSIGNED_SHIFTED) {
                    return false;
                }
                int wantOffZ = targetZ - gz * gridSize - margin;
                long stZ = (stX * LCG_MULT + LCG_ADD) & MASK_48;
                int bZ = (int) (stZ >>> 17);
                if (bZ < 2147483000) {
                    return (((bZ - wantOffZ) * INV567_32) ^ Integer.MIN_VALUE) <= MAX_Q567_UNSIGNED_SHIFTED;
                }
            }
        }

        int[] offs = new int[2];
        long stAfterX = nextIntState(stPreX, bound, offs, 0);
        int predX = gx * gridSize + margin + offs[0];
        if (hasExactBlock ? (predX != targetX) : ((predX >> 4) != targetX)) {
            return false;
        }
        nextIntState(stAfterX, bound, offs, 1);
        int predZ = gz * gridSize + margin + offs[1];
        return hasExactBlock ? (predZ == targetZ) : ((predZ >> 4) == targetZ);
    }

    /**
     * 针对任意偶数 {@code bound}（如 GTNH 村庄 {@code bound=20 -> mod 4}、Witchery {@code bound=12 -> mod 4}、
     * 雪屋/神殿 {@code bound=24 -> mod 8}）的广义低 20 位同余快速校验。
     *
     * <p>设 {@code mod = min(8, lowestOneBit(bound))}，由于 {@code bound} 不是 2 的幂时
     * {@code (bits % bound) % mod == (bits & (mod - 1)) == ((state >>> 17) & (mod - 1))}，
     * 该同余条件严格仅取决于 {@code low20 = s48 & 0xFFFFFL}！
     */
    public static boolean matchesStructureLow20(long low20, StructureObs obs) {
        if (obs == null || obs.type.kind != GeneratorKind.MAPGEN_UNIFORM) {
            return true;
        }
        int bound = obs.offsetRange;
        if ((bound & -bound) == bound) {
            // 纯 2 的幂上限在 Java Random.nextInt 中使用高位乘法 (bound * (state >>> 17)) >> 31，不走 % bound
            return true;
        }
        int mod = obs.lowBitModulus();
        if (mod <= 1) {
            return true;
        }
        int mask = mod - 1;
        long seedLow = (((long) obs.regionX * REGION_X_MULT
                + (long) obs.regionZ * REGION_Z_MULT
                + low20
                + obs.type.salt) ^ LCG_MULT) & MASK_20;

        long s1 = (seedLow * LCG_MULT + LCG_ADD) & MASK_20;
        if ((((int) (s1 >>> 17)) & mask) != (obs.offsetX & mask)) {
            return false;
        }
        long s2 = (s1 * LCG_MULT + LCG_ADD) & MASK_20;
        return (((int) (s2 >>> 17)) & mask) == (obs.offsetZ & mask);
    }

    /**
     * 检查候选 48 位种子 {@code s48} 能否在 {@code maxAttempts} 次尝试内（通常为 1 或 2 次）
     * 生成与观测矿脉名称一致且高度区间重叠的 GTNH 矿脉。
     */
    public static boolean matchesGtnhVein(long s48, GtnhVeinObs obs, List<VeinDef> dimVeins,
                                          int totalWeight, int oreVeinChance, int maxAttempts) {
        if (dimVeins == null || dimVeins.isEmpty() || totalWeight <= 0) return true;
        long oreveinSeed = GtnhOreSimMath.computeOreVeinSeed(s48, obs.dimId, obs.oreseedX, obs.oreseedZ);
        if (!GtnhOreSimMath.rollChancePasses(oreveinSeed, oreVeinChance)) {
            return false;
        }
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(
                    oreveinSeed, attempt, dimVeins, totalWeight, obs.oreseedX, obs.oreseedZ);
            if (roll == null) break;
            if (!roll.vein.internalName.equals(obs.veinInternalName)) {
                continue;
            }
            // 矿脉实际占据的高度区间为 [veinMinY - 1 .. veinMinY + 7]
            int rollMinY = roll.veinMinY - 1;
            int rollMaxY = roll.veinMinY + 7;
            if (obs.observedMaxY >= rollMinY && obs.observedMinY <= rollMaxY) {
                return true;
            }
        }
        return false;
    }

    /** 阶段 1：找出与所有给定结构观测均相容的全部低 20 位候选值。 */
    public static int[] findValidLow20(List<StructureObs> structures) {
        if (structures == null || structures.isEmpty()) {
            return new int[0];
        }
        List<Integer> matches = new ArrayList<>();
        for (int low20 = 0; low20 < (1 << 20); low20++) {
            boolean ok = true;
            for (int i = 0, n = structures.size(); i < n; i++) {
                if (!matchesStructureLow20(low20, structures.get(i))) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                matches.add(low20);
            }
        }
        int[] out = new int[matches.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = matches.get(i);
        }
        return out;
    }

    /**
     * 阶段 1 + 阶段 2：综合 GTNH / 1.7.10 结构与 GTNH 矿脉观测的完整并行 48 位结构种子搜索。
     *
     * @param upperStart 28 位高位扫描的包含起始值（全量搜索传 0）
     * @param upperEndExclusive 28 位高位扫描的不包含结束值（全量搜索传 1 << 28）
     */
    public static List<Long> crackStructureSeeds48(List<StructureObs> structures,
                                                   List<GtnhVeinObs> gtnhVeins,
                                                   List<VeinDef> overworldVeins,
                                                   int overworldTotalWeight,
                                                   int overworldChance,
                                                   int upperStart,
                                                   int upperEndExclusive,
                                                   int maxResults,
                                                   AtomicBoolean cancelled,
                                                   AtomicLong checkedCounter,
                                                   AtomicLong totalWorkOut) {
        if (structures == null || structures.isEmpty()) {
            return Collections.emptyList();
        }

        // 1. 先利用【所有】观测结构提取低 20 位同余约束（GTNH 村庄 mod 4、Witchery mod 4、雪屋/神殿 mod 8）
        int[] validLow20 = findValidLow20(structures);
        if (validLow20.length == 0) {
            return Collections.emptyList();
        }

        // 2. 选择外层 CRT 步进次数最少的结构作为主步进锚点：
        //    AE2 原点陨石 (lcm=4536, 47万步) > LootGames 地牢 (lcm=296, 725万~1451万步)
        //    > GTNH 村庄 (lcm=40, 5368万步) > 雪屋/Witchery (lcm=24, 8947万步)！
        //    其余结构按「单次校验成本最低 / 淘汰率最高」排序（单步加法结构优先于多步 AE2 网格结构）。
        List<StructureObs> ordered = new ArrayList<>(structures);
        ordered.sort(Comparator.comparingLong(GtnhSeedCrackerMath::estimatedCrtStepsPerLow20));
        if (ordered.size() > 2) {
            ordered.subList(1, ordered.size()).sort(Comparator.comparingInt(GtnhSeedCrackerMath::filterCostScore));
        }

        int uStart = Math.max(0, upperStart);
        int uEnd = Math.min(1 << 28, upperEndExclusive);
        if (uEnd <= uStart) return Collections.emptyList();

        boolean fullRange = (uStart == 0 && uEnd == (1 << 28));
        StructureObs anchor = ordered.get(0);
        if (fullRange && canUseCrtStepper(anchor)) {
            return crackWithAnchorCrtStepper(ordered, validLow20, gtnhVeins, overworldVeins,
                    overworldTotalWeight, overworldChance, maxResults, cancelled, checkedCounter, totalWorkOut);
        }

        return crackWithUpperWindowScan(ordered, validLow20, gtnhVeins, overworldVeins,
                overworldTotalWeight, overworldChance, uStart, uEnd, maxResults,
                cancelled, checkedCounter, totalWorkOut);
    }

    /**
     * 判断给定结构观测是否支持作为全量 48 位空间的 CRT 线性步进主锚点：
     * 非 2 的幂均匀网格结构、奇数上限 {@code LootGames} 菱形地牢，或位于原点 {@code (0,0)} 网格且带精确方块坐标的 {@code AE2} 陨石。
     */
    private static boolean canUseCrtStepper(StructureObs s) {
        if (s == null) return false;
        int b = s.offsetRange;
        if (s.type.kind == GeneratorKind.MAPGEN_UNIFORM) {
            return b > 1 && (b & -b) != b;
        }
        if (s.type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
            return b > 1 && ((b & 1) == 1);
        }
        if (s.type.kind == GeneratorKind.AE2_METEORITE_GRID) {
            return s.hasExactBlockPos && s.regionX == 0 && s.regionZ == 0 && b > 1 && ((b & 1) == 1);
        }
        return false;
    }

    /** 估算在固定单个 {@code low20} 后，将该结构作为 CRT 主步进锚点所需的外层步数（越小越快）。 */
    private static long estimatedCrtStepsPerLow20(StructureObs s) {
        if (!canUseCrtStepper(s)) {
            return Long.MAX_VALUE;
        }
        int b = s.offsetRange;
        int gcd0 = gcd(b, 8);
        long lcm0 = ((long) (b / gcd0)) * 8L;
        long baseSteps = ((1L << 31) + lcm0 - 1L) / lcm0;
        if (s.type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
            int branches = (s.offsetX >= 4 && s.offsetX - 3 <= b - 1) ? 2 : 1;
            return baseSteps * branches;
        }
        return baseSteps;
    }

    /** 评估非锚点附加过滤结构的单次测试开销与淘汰性价比（越小越应前置短路）。 */
    private static int filterCostScore(StructureObs s) {
        if (s == null) return 1000;
        if (s.type.kind == GeneratorKind.AE2_METEORITE_GRID) {
            // 原点 (0,0) 陨石仅需 1 次合并乘法即可淘汰 99.82%；非原点陨石需 5 次乘法，排在单步加法结构之后！
            return (s.regionX == 0 && s.regionZ == 0 && s.hasExactBlockPos) ? 5 : 50;
        }
        if (s.type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
            return 10; // 1 次乘法直接淘汰 94.6% ~ 97.3%
        }
        if (s.type.kind == GeneratorKind.MAPGEN_UNIFORM) {
            return (s.offsetRange == 20) ? 15 : 20; // 1 次乘法无除法淘汰 80% (村庄) 或 66.7% (雪屋/柳条人)
        }
        return 35; // 三角分布海底神殿 (2 次乘法)
    }

    /** 预编译的零分配、零硬件除法结构快速过滤器。 */
    private static final class CompiledFilter {
        private static final int MODE_UNIFORM_MOD5 = 1;
        private static final int MODE_UNIFORM_MOD3 = 2;
        private static final int MODE_LOOTGAMES_37 = 3;
        private static final int MODE_AE2_FAST = 4;
        private static final int MODE_GENERIC = 5;

        final StructureObs raw;
        final int mode;
        final long c;
        final int offX;
        final int offZ;
        final int pow2Mask;

        CompiledFilter(StructureObs s) {
            this.raw = s;
            GeneratorKind kind = s.type.kind;
            if (kind == GeneratorKind.MAPGEN_UNIFORM && s.offsetRange == 20) {
                this.mode = MODE_UNIFORM_MOD5;
                this.c = ((long) s.regionX * REGION_X_MULT + (long) s.regionZ * REGION_Z_MULT + s.type.salt) & MASK_48;
                this.offX = s.offsetX;
                this.offZ = s.offsetZ;
                this.pow2Mask = 3;
            } else if (kind == GeneratorKind.MAPGEN_UNIFORM && (s.offsetRange == 24 || s.offsetRange == 12)) {
                this.mode = MODE_UNIFORM_MOD3;
                this.c = ((long) s.regionX * REGION_X_MULT + (long) s.regionZ * REGION_Z_MULT + s.type.salt) & MASK_48;
                this.offX = s.offsetX;
                this.offZ = s.offsetZ;
                this.pow2Mask = (s.offsetRange == 24) ? 7 : 3;
            } else if (kind == GeneratorKind.LOOTGAMES_RHOMBUS && s.offsetRange == 37) {
                this.mode = MODE_LOOTGAMES_37;
                this.c = ((long) s.regionX + (long) (s.regionZ << 14)) & MASK_48;
                this.offX = s.offsetX;
                this.offZ = s.offsetZ;
                this.pow2Mask = 0;
            } else if (kind == GeneratorKind.AE2_METEORITE_GRID) {
                this.mode = MODE_AE2_FAST;
                this.c = 0L;
                this.offX = s.hasExactBlockPos ? s.blockX : s.chunkX;
                this.offZ = s.hasExactBlockPos ? s.blockZ : s.chunkZ;
                this.pow2Mask = s.hasExactBlockPos ? 1 : 0;
            } else {
                this.mode = MODE_GENERIC;
                this.c = 0L;
                this.offX = s.offsetX;
                this.offZ = s.offsetZ;
                this.pow2Mask = 0;
            }
        }

        /**
         * 利用 32 位无符号 Granlund-Montgomery 乘法逆元（{@code INV5_32} / {@code INV3_32} / {@code INV37_32}）
         * 执行零硬件除法的快速结构偏移校验；仅当 31 位随机数落入极罕见的拒绝采样尾部（{@code >= 2147483600}）时回退完整校验。
         */
        boolean matches(long s48) {
            switch (mode) {
                case MODE_UNIFORM_MOD5: {
                    long st1 = (((((s48 + c) & MASK_48) ^ LCG_MULT) * LCG_MULT) + LCG_ADD) & MASK_48;
                    int b1 = (int) (st1 >>> 17);
                    if (b1 >= 2147483600) return matchesStructureFull(s48, raw);
                    if ((b1 & 3) != (offX & 3)) return false;
                    if ((((b1 - offX) * INV5_32) ^ Integer.MIN_VALUE) > MAX_Q5_UNSIGNED_SHIFTED) return false;
                    long st2 = (st1 * LCG_MULT + LCG_ADD) & MASK_48;
                    int b2 = (int) (st2 >>> 17);
                    if (b2 >= 2147483600) return matchesStructureFull(s48, raw);
                    if ((b2 & 3) != (offZ & 3)) return false;
                    return (((b2 - offZ) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED;
                }
                case MODE_UNIFORM_MOD3: {
                    long st1 = (((((s48 + c) & MASK_48) ^ LCG_MULT) * LCG_MULT) + LCG_ADD) & MASK_48;
                    int b1 = (int) (st1 >>> 17);
                    if (b1 >= 2147483600) return matchesStructureFull(s48, raw);
                    if ((b1 & pow2Mask) != (offX & pow2Mask)) return false;
                    if ((((b1 - offX) * INV3_32) ^ Integer.MIN_VALUE) > MAX_Q3_UNSIGNED_SHIFTED) return false;
                    long st2 = (st1 * LCG_MULT + LCG_ADD) & MASK_48;
                    int b2 = (int) (st2 >>> 17);
                    if (b2 >= 2147483600) return matchesStructureFull(s48, raw);
                    if ((b2 & pow2Mask) != (offZ & pow2Mask)) return false;
                    return (((b2 - offZ) * INV3_32) ^ Integer.MIN_VALUE) <= MAX_Q3_UNSIGNED_SHIFTED;
                }
                case MODE_LOOTGAMES_37: {
                    long st1 = (((((s48 + c) & MASK_48) ^ LCG_MULT) * LCG_MULT) + LCG_ADD) & MASK_48;
                    int b1 = (int) (st1 >>> 17);
                    if (b1 >= 2147483600) return matchesStructureFull(s48, raw);
                    int qU = (b1 - (offX - 3)) * INV37_32;
                    boolean exactU = ((qU ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED);
                    boolean minus1U = !exactU && offX >= 4
                            && (((qU + INV37_32) ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED);
                    if (!exactU && !minus1U) return false;

                    long st2 = (st1 * LCG_MULT + LCG_ADD) & MASK_48;
                    int b2 = (int) (st2 >>> 17);
                    if (b2 >= 2147483600) return matchesStructureFull(s48, raw);
                    int qV = (b2 - (offZ - 3)) * INV37_32;
                    if (((qV ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED)) return true;
                    return minus1U && offZ >= 4
                            && (((qV + INV37_32) ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED);
                }
                case MODE_AE2_FAST:
                    return matchesAe2MeteoriteFast(s48, raw.regionX, raw.regionZ, raw.spacing,
                            pow2Mask == 1, offX, offZ);
                default:
                    return matchesStructureFull(s48, raw);
            }
        }
    }

    /** 欧几里得最大公约数计算（用于求解 CRT 同余步长 {@code lcm(bound, 8)}）。 */
    private static int gcd(int a, int b) {
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    /**
     * 全量 48 位空间的高性能多锚点 CRT 线性步进求解器：
     * 支持将 {@code AE2 原点陨石 (lcm=4536)}、{@code LootGames 地牢 (lcm=296)} 或 {@code GTNH 村庄 (lcm=40)}
     * 作为高步长主步进器，内层采用左移 16 位免掩码 64 位寄存器溢出步进与无除法 Granlund-Montgomery 比较。
     */
    private static List<Long> crackWithAnchorCrtStepper(List<StructureObs> ordered,
                                                        int[] validLow20,
                                                        List<GtnhVeinObs> gtnhVeins,
                                                        List<VeinDef> overworldVeins,
                                                        int overworldTotalWeight,
                                                        int overworldChance,
                                                        int maxResults,
                                                        AtomicBoolean cancelled,
                                                        AtomicLong checkedCounter,
                                                        AtomicLong totalWorkOut) {
        final StructureObs anchor = ordered.get(0);
        final int bound0 = anchor.offsetRange;
        final int gcd0 = gcd(bound0, 8);
        final int lcm0 = (bound0 / gcd0) * 8;
        final long step1 = ((long) lcm0) << 17;
        final long step2 = (step1 * LCG_MULT) & MASK_48;

        final long c0;
        final long anchorMult;
        final long anchorAdd;
        final long anchorInvMult;
        final int[] branchOffX;
        final int[] branchOffZ;
        final int[] branchFastMode;

        if (anchor.type.kind == GeneratorKind.AE2_METEORITE_GRID) {
            int gridSize = Math.max(80, anchor.spacing);
            int margin = Math.max(1, gridSize / 10);
            c0 = 0L;
            anchorMult = LCG_MULT_3;
            anchorAdd = LCG_ADD_3;
            anchorInvMult = INV_LCG_MULT_3;
            int ox = anchor.blockX - margin;
            int oz = anchor.blockZ - margin;
            branchOffX = new int[]{ox};
            branchOffZ = new int[]{oz};
            branchFastMode = new int[]{bound0 == 567 ? 567 : 0};
        } else if (anchor.type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
            c0 = ((long) anchor.regionX + (long) (anchor.regionZ << 14)) & MASK_48;
            anchorMult = LCG_MULT;
            anchorAdd = LCG_ADD;
            anchorInvMult = INV_LCG_MULT;
            int modU = anchor.offsetX;
            int modV = anchor.offsetZ;
            int baseMode = (bound0 == 37) ? 37 : 0;
            if (modU >= 4 && modU - 3 < bound0) {
                branchOffX = new int[]{modU - 3, modU - 4};
                if (modV >= 4 && baseMode == 37) {
                    branchOffZ = new int[]{modV - 3, modV - 4};
                    branchFastMode = new int[]{37, 372};
                } else {
                    branchOffZ = new int[]{modV - 3, 0};
                    branchFastMode = new int[]{baseMode, baseMode};
                }
            } else {
                branchOffX = new int[]{modU - 3};
                branchOffZ = new int[]{modV - 3};
                branchFastMode = new int[]{baseMode};
            }
        } else {
            c0 = ((long) anchor.regionX * REGION_X_MULT + (long) anchor.regionZ * REGION_Z_MULT + anchor.type.salt) & MASK_48;
            anchorMult = LCG_MULT;
            anchorAdd = LCG_ADD;
            anchorInvMult = INV_LCG_MULT;
            int oddFactor = bound0 / gcd0;
            int fm = (oddFactor == 5) ? 5 : ((oddFactor == 3) ? 3 : 0);
            branchOffX = new int[]{anchor.offsetX};
            branchOffZ = new int[]{anchor.offsetZ};
            branchFastMode = new int[]{fm};
        }

        final CompiledFilter[] filters = new CompiledFilter[Math.max(0, ordered.size() - 1)];
        for (int i = 1; i < ordered.size(); i++) {
            filters[i - 1] = new CompiledFilter(ordered.get(i));
        }

        final long approxStepsPerLow = (((1L << 31) + lcm0 - 1L) / lcm0) * branchOffX.length;
        if (totalWorkOut != null) {
            totalWorkOut.set(Math.max(1L, (long) validLow20.length * approxStepsPerLow));
        }

        // 使用固定种子的确定性洗牌均匀打散 validLow20，使高置信度唯一解早停在任意种子上均稳定获得期望 2x 提速
        if (validLow20.length >= 64) {
            long rng = 0x9E3779B97F4A7C15L;
            for (int i = validLow20.length - 1; i > 0; i--) {
                rng ^= (rng << 21);
                rng ^= (rng >>> 35);
                rng ^= (rng << 4);
                int j = (int) ((rng & 0x7FFFFFFFL) % (i + 1));
                int tmp = validLow20[i];
                validLow20[i] = validLow20[j];
                validLow20[j] = tmp;
            }
        }

        final List<GtnhVeinObs> topVeinsRaw = prepareConsensusOverworldVeins(gtnhVeins, 16);
        final CompiledVeinObs[] compiledTopVeins = compileOverworldVeins(topVeinsRaw, overworldVeins);
        final CompiledVeinObs[] compiledAllVeins = (gtnhVeins != null && gtnhVeins.size() > topVeinsRaw.size())
                ? compileOverworldVeins(gtnhVeins, overworldVeins)
                : compiledTopVeins;
        final boolean checkVeins = compiledTopVeins.length > 0 && overworldTotalWeight > 0;
        final int initialMinTopScore = checkVeins ? baseConsensusScoreFloor(compiledTopVeins.length) : 0;

        // 当结构熵 + 匹配矿脉熵 >= 68 bits（全 2^48 空间期望假阳性 < 10^-6）时即可数学确认唯一真种子并立即早停！
        final double structBits = estimateConstraintBits(ordered, Collections.emptyList());
        final int neededVeinScoreFor68Bits = (int) Math.ceil(Math.max(16.0, 68.0 - structBits) / 0.52);
        final int confirmedUniqueScore = (checkVeins && compiledAllVeins.length * 10 >= neededVeinScoreFor68Bits + 10)
                ? neededVeinScoreFor68Bits
                : Integer.MAX_VALUE;

        final TopKCandidateCollector collector = new TopKCandidateCollector(
                Math.max(maxResults * 8, 128), checkVeins, initialMinTopScore, confirmedUniqueScore);

        final CrtSearchContext ctx = new CrtSearchContext(
                anchor, c0, anchorAdd, anchorInvMult, filters, checkVeins,
                compiledTopVeins, compiledAllVeins, overworldTotalWeight, overworldChance, collector);

        if (validLow20.length >= 32) {
            IntStream.range(0, validLow20.length).parallel().forEach(idx -> {
                if ((cancelled != null && cancelled.get()) || collector.shouldStop()) return;
                int low20 = validLow20[idx];
                for (int b = 0; b < branchOffX.length; b++) {
                    if ((cancelled != null && cancelled.get()) || collector.shouldStop()) return;
                    scanSingleLow20Crt(low20, ctx, anchorMult, bound0, branchOffX[b], branchOffZ[b],
                            gcd0, lcm0, step1, step2, branchFastMode[b],
                            0, Integer.MAX_VALUE, cancelled, checkedCounter);
                }
            });
        } else {
            final int sliceSize = 1 << 16;
            for (int low20 : validLow20) {
                if ((cancelled != null && cancelled.get()) || collector.shouldStop()) break;

                long state0Low = ((c0 + (low20 & MASK_20)) ^ LCG_MULT) & MASK_20;
                long state1Low = (state0Low * anchorMult + anchorAdd) & MASK_20;
                int b3 = ((int) (state1Low >>> 17)) & 7;
                for (int b = 0; b < branchOffX.length; b++) {
                    if ((cancelled != null && cancelled.get()) || collector.shouldStop()) break;
                    final int offXb = branchOffX[b];
                    final int offZb = branchOffZ[b];
                    final int fmb = branchFastMode[b];
                    int r0 = findCrtResidue(offXb, b3, bound0, gcd0, lcm0);
                    if (r0 < 0) continue;
                    int totalK = (int) ((((1L << 31) - 1L - r0) / lcm0) + 1L);
                    int numSlices = (totalK + sliceSize - 1) / sliceSize;

                    IntStream.range(0, numSlices).parallel().forEach(slice -> {
                        if ((cancelled != null && cancelled.get()) || collector.shouldStop()) return;
                        int kStart = slice * sliceSize;
                        int kEnd = Math.min(totalK, kStart + sliceSize);
                        scanSingleLow20Crt(low20, ctx, anchorMult, bound0, offXb, offZb,
                                gcd0, lcm0, step1, step2, fmb,
                                kStart, kEnd, cancelled, checkedCounter);
                    });
                }
            }
        }

        return collector.toRankedList(maxResults);
    }

    /** 打包 CRT 内层热路径常量，将慢路径调用参数从 17 个压缩至 3 个以便 HotSpot C2 内联并消除栈溢出。 */
    private static final class CrtSearchContext {
        final StructureObs anchor;
        final long c0;
        final long anchorAdd;
        final long anchorInvMult;
        final CompiledFilter filter0;
        final CompiledFilter[] filters;
        final boolean checkVeins;
        final CompiledVeinObs[] topVeins;
        final CompiledVeinObs[] allVeins;
        final int totalWeight;
        final int oreVeinChance;
        final TopKCandidateCollector collector;

        CrtSearchContext(StructureObs anchor, long c0, long anchorAdd, long anchorInvMult,
                         CompiledFilter[] filters, boolean checkVeins,
                         CompiledVeinObs[] topVeins, CompiledVeinObs[] allVeins,
                         int totalWeight, int oreVeinChance, TopKCandidateCollector collector) {
            this.anchor = anchor;
            this.c0 = c0;
            this.anchorAdd = anchorAdd;
            this.anchorInvMult = anchorInvMult;
            this.filter0 = filters.length > 0 ? filters[0] : null;
            this.filters = filters;
            this.checkVeins = checkVeins;
            this.topVeins = topVeins;
            this.allVeins = allVeins;
            this.totalWeight = totalWeight;
            this.oreVeinChance = oreVeinChance;
            this.collector = collector;
        }
    }

    /**
     * 预编译的零分配、零锁、{@code O(1)} 区间判定的 GTNH 矿脉快速过滤器：
     * 彻底消除 {@code new PureXstr()} 触发 {@code java.util.Random} 全局 {@code seedUniquifier}
     * 16 核原子 CAS 争用、{@code new VeinRoll} 堆分配以及 45 条矿脉列表的线性扫描！
     */
    private static final class CompiledVeinObs {
        final long coordXor;
        final int weightStart;
        final int weightEnd;
        final int primaryId;
        final int layerMinY;
        final int yRange;
        final int obsMinY;
        final int obsMaxY;

        CompiledVeinObs(long coordXor, int weightStart, int weightEnd, int primaryId,
                        int layerMinY, int yRange, int obsMinY, int obsMaxY) {
            this.coordXor = coordXor;
            this.weightStart = weightStart;
            this.weightEnd = weightEnd;
            this.primaryId = primaryId;
            this.layerMinY = layerMinY;
            this.yRange = yRange;
            this.obsMinY = obsMinY;
            this.obsMaxY = obsMaxY;
        }

        int matchingAttempt(long s48, int totalWeight, int oreVeinChance, int maxAttempts) {
            long oreveinSeed = (s48 << 16) ^ coordXor;
            if (xstrFirstInt(oreveinSeed, 100) >= oreVeinChance) {
                return -1;
            }
            long hBase = com.gtnhrts.oresim.math.PureFnv1a64.hashStep(
                    com.gtnhrts.oresim.math.PureFnv1a64.INITIAL_STATE, oreveinSeed);
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                long h = com.gtnhrts.oresim.math.PureFnv1a64.hashStep(hBase, attempt);
                int r = xstrFirstInt(h, totalWeight);
                if (r < weightStart || r >= weightEnd) {
                    continue;
                }
                long placementSeed = com.gtnhrts.oresim.math.PureFnv1a64.hashStep(h, primaryId);
                int veinMinY = layerMinY + xstrFirstInt(placementSeed, yRange);
                if (obsMaxY >= veinMinY - 1 && obsMinY <= veinMinY + 7) {
                    return attempt;
                }
            }
            return -1;
        }
    }

    /** 零对象分配复现 GT5u {@code XSTR} 异或移位伪随机数发生器的首步 {@code nextInt(n)}（种子为 0 时按 XSTR 规范替换默认种子 42L）。 */
    private static int xstrFirstInt(long rawSeed, int n) {
        long x = (rawSeed == 0L) ? 42L : rawSeed;
        x ^= (x << 21);
        x ^= (x >>> 35);
        x ^= (x << 4);
        int r = ((int) x) % n;
        return r < 0 ? -r : r;
    }

    /** 将主世界矿脉观测列表预编译为累计权重命中区间 {@code [wStart, wEnd)} 与坐标异或常量数组，实现热路径 {@code O(1)} 无锁矿脉匹配。 */
    private static CompiledVeinObs[] compileOverworldVeins(List<GtnhVeinObs> obsList, List<VeinDef> dimVeins) {
        if (obsList == null || obsList.isEmpty() || dimVeins == null || dimVeins.isEmpty()) {
            return new CompiledVeinObs[0];
        }
        List<CompiledVeinObs> out = new ArrayList<>(obsList.size());
        for (int i = 0, n = obsList.size(); i < n; i++) {
            GtnhVeinObs vo = obsList.get(i);
            if (vo == null || vo.dimId != 0) continue;
            int cum = 0;
            VeinDef matchedDef = null;
            int wStart = 0;
            for (int j = 0, m = dimVeins.size(); j < m; j++) {
                VeinDef vd = dimVeins.get(j);
                if (vd.internalName.equals(vo.veinInternalName)) {
                    matchedDef = vd;
                    wStart = cum;
                    break;
                }
                cum += vd.weight;
            }
            if (matchedDef == null) continue;
            long coordXor = (((long) vo.dimId & 255L) << 56)
                    | (((long) vo.oreseedX & 268435455L) << 28)
                    | ((long) vo.oreseedZ & 268435455L);
            int yRange = Math.max(1, matchedDef.maxY - matchedDef.minY - 5);
            out.add(new CompiledVeinObs(coordXor, wStart, wStart + matchedDef.weight,
                    matchedDef.primaryId, matchedDef.minY, yRange, vo.observedMinY, vo.observedMaxY));
        }
        return out.toArray(new CompiledVeinObs[0]);
    }

    /**
     * 线程安全的分支定界（Branch-and-Bound）Top-K 候选种子收集器：
     * 当带矿脉约束时【绝不因假阳性满额而提前中止扫描】，而是动态抬升最低矿脉共识得分阈值，
     * 既确保位于末尾分片的真种子 100% 不会漏检，又能在扫描中后期通过更高的得分下界提前剪枝假阳性！
     */
    private static final class TopKCandidateCollector {
        private final int capacity;
        private final boolean hasVeins;
        private final int confirmedUniqueFullScore;
        private final java.util.concurrent.atomic.AtomicInteger dynamicMinTopScore;
        private final long[] seeds;
        private final int[] fullScores;
        private final int[] topScores;
        private volatile int count = 0;
        private volatile boolean confirmedUnique = false;

        TopKCandidateCollector(int capacity, boolean hasVeins, int initialMinTopScore, int confirmedUniqueFullScore) {
            this.capacity = Math.max(1, capacity);
            this.hasVeins = hasVeins;
            this.confirmedUniqueFullScore = confirmedUniqueFullScore;
            this.dynamicMinTopScore = new java.util.concurrent.atomic.AtomicInteger(initialMinTopScore);
            this.seeds = new long[this.capacity];
            this.fullScores = new int[this.capacity];
            this.topScores = new int[this.capacity];
        }

        boolean shouldStop() {
            return confirmedUnique || (!hasVeins && count >= capacity);
        }

        int currentMinTopScore() {
            return dynamicMinTopScore.get();
        }

        synchronized void offer(long s48, int topScore, int fullScore) {
            for (int i = 0; i < count; i++) {
                if (seeds[i] == s48) return;
            }
            if (hasVeins && fullScore >= confirmedUniqueFullScore) {
                confirmedUnique = true;
            }
            if (count < capacity) {
                insertSorted(count++, s48, topScore, fullScore);
                if (hasVeins && count == capacity) {
                    recomputeDynamicFloor();
                }
                return;
            }
            if (!hasVeins || fullScore <= fullScores[capacity - 1]) {
                return;
            }
            insertSorted(capacity - 1, s48, topScore, fullScore);
            recomputeDynamicFloor();
        }

        private void insertSorted(int pos, long s48, int topScore, int fullScore) {
            while (pos > 0 && fullScores[pos - 1] < fullScore) {
                seeds[pos] = seeds[pos - 1];
                topScores[pos] = topScores[pos - 1];
                fullScores[pos] = fullScores[pos - 1];
                pos--;
            }
            seeds[pos] = s48;
            topScores[pos] = topScore;
            fullScores[pos] = fullScore;
        }

        private void recomputeDynamicFloor() {
            int minTop = Integer.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                if (topScores[i] < minTop) minTop = topScores[i];
            }
            if (minTop != Integer.MAX_VALUE && minTop > dynamicMinTopScore.get()) {
                dynamicMinTopScore.set(minTop);
            }
        }

        synchronized List<Long> toRankedList(int maxResults) {
            int n = Math.min(count, Math.max(1, maxResults));
            List<Long> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(seeds[i]);
            }
            return out;
        }
    }

    /** 根据参与共识校验的高置信主世界矿脉条数 {@code m}，计算候选种子入围所需的初始最低矿脉共识得分下界。 */
    private static int baseConsensusScoreFloor(int m) {
        if (m <= 0) return 0;
        if (m == 1) return 8;
        if (m == 2) return 14;
        return Math.max(16, (int) Math.ceil(m * 6.2));
    }

    /** 在 {@code [0 .. lcm0 - 1]} 范围内求解同时满足 {@code r % bound0 == offX0} 且 {@code (r & 7) == b3} 的唯一 CRT 起始余数。 */
    private static int findCrtResidue(int offX0, int b3, int bound0, int gcd0, int lcm0) {
        if ((offX0 % gcd0) != (b3 % gcd0)) return -1;
        for (int cand = offX0; cand < lcm0; cand += bound0) {
            if ((cand & 7) == b3) {
                return cand;
            }
        }
        return -1;
    }

    /**
     * 针对单个低 20 位候选 {@code low20}，按 CRT 步长 {@code step1 = lcm0 << 17} 线性步进 {@code state1}，
     * 并利用左移 16 位的 64 位无掩码溢出加法同步推进 {@code state2Shifted}，在寄存器内完成零除法 {@code offZ0} 过滤。
     */
    private static void scanSingleLow20Crt(int low20,
                                           CrtSearchContext ctx,
                                           long anchorMult,
                                           int bound0,
                                           int offX0,
                                           int offZ0,
                                           int gcd0,
                                           int lcm0,
                                           long step1,
                                           long step2,
                                           int fastMode,
                                           int kStart,
                                           int kEndLimit,
                                           AtomicBoolean cancelled,
                                           AtomicLong checkedCounter) {
        long state0Low = ((ctx.c0 + (low20 & MASK_20)) ^ LCG_MULT) & MASK_20;
        long state1Low = (state0Low * anchorMult + ctx.anchorAdd) & MASK_20;
        long low17 = state1Low & 0x1FFFFL;
        int b3 = ((int) (state1Low >>> 17)) & 7;
        int r0 = findCrtResidue(offX0, b3, bound0, gcd0, lcm0);
        if (r0 < 0) return;

        int totalK = (int) ((((1L << 31) - 1L - r0) / lcm0) + 1L);
        int end = Math.min(totalK, kEndLimit);
        if (kStart >= end) return;

        final long baseState1 = ((((long) r0 + (long) kStart * lcm0) << 17) | low17);
        long state2Shifted = ((baseState1 * LCG_MULT + LCG_ADD) & MASK_48) << 16;
        final long step2Shifted = step2 << 16;
        final TopKCandidateCollector collector = ctx.collector;
        final int blockSize = 1 << 18;

        for (int blockStart = kStart; blockStart < end; blockStart += blockSize) {
            if ((cancelled != null && cancelled.get()) || collector.shouldStop()) {
                return;
            }
            int blockEnd = Math.min(end, blockStart + blockSize);

            if (fastMode == 37) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV37_32) ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED) {
                        verifyAndCollectCandidate(baseState1 + (long) (k - kStart) * step1, bits2, ctx);
                    }
                }
            } else if (fastMode == 372) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    int q = (bits2 - offZ0) * INV37_32;
                    if (((q ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED)
                            || (((q - INV37_32) ^ Integer.MIN_VALUE) <= MAX_Q37_UNSIGNED_SHIFTED)) {
                        verifyAndCollectCandidate(baseState1 + (long) (k - kStart) * step1, bits2, ctx);
                    }
                }
            } else if (fastMode == 5 && ctx.filter0 != null && ctx.filter0.mode == CompiledFilter.MODE_UNIFORM_MOD5) {
                // 针对「第 1、第 2 个结构均为 GTNH 村庄」的高频热路径直接寄存器内联，免除 96% 的慢路径调用！
                final long c0Local = ctx.c0;
                final long c1Local = ctx.filter0.c;
                final int offX1 = ctx.filter0.offX;
                final int offZ1 = ctx.filter0.offZ;
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED) {
                        long curState1 = baseState1 + (long) (k - kStart) * step1;
                        long s48 = (((((curState1 - LCG_ADD) * INV_LCG_MULT) & MASK_48) ^ LCG_MULT) - c0Local) & MASK_48;
                        long st1B = (((((s48 + c1Local) & MASK_48) ^ LCG_MULT) * LCG_MULT) + LCG_ADD) & MASK_48;
                        int b1B = (int) (st1B >>> 17);
                        if ((((b1B - offX1) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED || b1B >= 2147483600) {
                            long st2B = (st1B * LCG_MULT + LCG_ADD) & MASK_48;
                            int b2B = (int) (st2B >>> 17);
                            if ((((b2B - offZ1) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED || b2B >= 2147483600) {
                                verifyAndCollectCandidate(curState1, bits2, ctx);
                            }
                        }
                    }
                }
            } else if (fastMode == 5) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED) {
                        verifyAndCollectCandidate(baseState1 + (long) (k - kStart) * step1, bits2, ctx);
                    }
                }
            } else if (fastMode == 3) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV3_32) ^ Integer.MIN_VALUE) <= MAX_Q3_UNSIGNED_SHIFTED) {
                        verifyAndCollectCandidate(baseState1 + (long) (k - kStart) * step1, bits2, ctx);
                    }
                }
            } else if (fastMode == 567) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV567_32) ^ Integer.MIN_VALUE) <= MAX_Q567_UNSIGNED_SHIFTED) {
                        verifyAndCollectCandidate(baseState1 + (long) (k - kStart) * step1, bits2, ctx);
                    }
                }
            } else {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((bits2 % bound0) == offZ0) {
                        verifyAndCollectCandidate(baseState1 + (long) (k - kStart) * step1, bits2, ctx);
                    }
                }
            }

            if (checkedCounter != null) {
                checkedCounter.addAndGet(blockEnd - blockStart);
            }
        }
    }

    /** 从通过主锚点初筛的 {@code curState1} 乘逆元一步反推候选 {@code s48}，依次执行其余结构快速过滤、边界重验与分支定界矿脉打分入池。 */
    private static void verifyAndCollectCandidate(long curState1, int bits2, CrtSearchContext ctx) {
        long state0 = ((curState1 - ctx.anchorAdd) * ctx.anchorInvMult) & MASK_48;
        long s48 = ((state0 ^ LCG_MULT) - ctx.c0) & MASK_48;

        CompiledFilter f0 = ctx.filter0;
        if (f0 != null) {
            if (!f0.matches(s48)) return;
            CompiledFilter[] filters = ctx.filters;
            for (int i = 1, n = filters.length; i < n; i++) {
                if (!filters[i].matches(s48)) {
                    return;
                }
            }
        }

        if (((curState1 >>> 17) >= 2147483000L || bits2 >= 2147483000)
                && !matchesStructureFull(s48, ctx.anchor)) {
            return;
        }

        if (!ctx.checkVeins) {
            ctx.collector.offer(s48, 0, 0);
            return;
        }

        int minReq = ctx.collector.currentMinTopScore();
        int topScore = scoreCompiledVeinsBranchAndBound(
                s48, ctx.topVeins, ctx.totalWeight, ctx.oreVeinChance, minReq);
        if (topScore < 0) {
            return;
        }
        int fullScore = (ctx.allVeins.length > ctx.topVeins.length)
                ? scoreCompiledVeinsAll(s48, ctx.allVeins, ctx.totalWeight, ctx.oreVeinChance)
                : topScore;
        ctx.collector.offer(s48, topScore, fullScore);
    }

    /** 带剩余满分上界剪枝（Branch-and-Bound）的高置信矿脉共识快速打分：一旦乐观剩余得分无法达到 {@code requiredScore} 立即返回 {@code -1}。 */
    private static int scoreCompiledVeinsBranchAndBound(long s48,
                                                        CompiledVeinObs[] topVeins,
                                                        int totalWeight,
                                                        int oreVeinChance,
                                                        int requiredScore) {
        int m = topVeins.length;
        int score = 0;
        for (int i = 0; i < m; i++) {
            int att = topVeins[i].matchingAttempt(s48, totalWeight, oreVeinChance, 8);
            if (att == 0) score += 10;
            else if (att == 1) score += 8;
            else if (att > 1) score += 4;

            if (score + (m - i - 1) * 10 < requiredScore) {
                return -1;
            }
        }
        return score >= requiredScore ? score : -1;
    }

    /** 对通过 Top-M 分支定界初筛的幸存候选种子，在全量已观测主世界矿脉上计算完整共识总分以支持唯一真种子早停判定。 */
    private static int scoreCompiledVeinsAll(long s48,
                                             CompiledVeinObs[] allVeins,
                                             int totalWeight,
                                             int oreVeinChance) {
        int score = 0;
        for (int i = 0, n = allVeins.length; i < n; i++) {
            int att = allVeins[i].matchingAttempt(s48, totalWeight, oreVeinChance, 8);
            if (att == 0) score += 10;
            else if (att == 1) score += 8;
            else if (att > 1) score += 4;
        }
        return score;
    }

    /** 面向局部高位窗口区间 {@code [uStart, uEnd)} 或非 CRT 锚点场景的多线程分片扫描回退求解器。 */
    private static List<Long> crackWithUpperWindowScan(List<StructureObs> ordered,
                                                       int[] validLow20,
                                                       List<GtnhVeinObs> gtnhVeins,
                                                       List<VeinDef> overworldVeins,
                                                       int overworldTotalWeight,
                                                       int overworldChance,
                                                       int uStart,
                                                       int uEnd,
                                                       int maxResults,
                                                       AtomicBoolean cancelled,
                                                       AtomicLong checkedCounter,
                                                       AtomicLong totalWorkOut) {
        long workPerLow = uEnd - uStart;
        if (totalWorkOut != null) {
            totalWorkOut.set((long) validLow20.length * workPerLow);
        }

        CopyOnWriteArrayList<Long> found = new CopyOnWriteArrayList<>();
        final int chunkSize = 1 << 16;
        int numSlices = (int) ((workPerLow + chunkSize - 1) / chunkSize);
        final List<GtnhVeinObs> topVeins = prepareConsensusOverworldVeins(gtnhVeins, 16);
        final boolean checkVeins = !topVeins.isEmpty()
                && overworldVeins != null && !overworldVeins.isEmpty();

        for (int low20 : validLow20) {
            if (cancelled != null && cancelled.get()) break;
            if (found.size() >= maxResults) break;

            final long lowBits = low20 & MASK_20;
            IntStream.range(0, numSlices).parallel().forEach(slice -> {
                if (cancelled != null && cancelled.get()) return;
                if (found.size() >= maxResults) return;

                int start = uStart + slice * chunkSize;
                int end = Math.min(uEnd, start + chunkSize);
                long localChecked = 0;

                for (int hi = start; hi < end; hi++) {
                    localChecked++;
                    long s48 = (((long) hi) << 20) | lowBits;

                    boolean structOk = true;
                    // 按排序后的结构列表逐一精确校验，随后对高置信主世界矿脉执行 >=70% 共识校验
                    for (int i = 0, n = ordered.size(); i < n; i++) {
                        if (!matchesStructureFull(s48, ordered.get(i))) {
                            structOk = false;
                            break;
                        }
                    }
                    if (!structOk) continue;

                    if (checkVeins && !matchesConsensusOverworldVeins(
                            s48, topVeins, overworldVeins, overworldTotalWeight, overworldChance)) {
                        continue;
                    }
                    if (!found.contains(s48)) {
                        found.add(s48);
                        if (found.size() >= maxResults) {
                            break;
                        }
                    }
                }
                if (checkedCounter != null) {
                    checkedCounter.addAndGet(localChecked);
                }
            });
        }

        return rankCandidatesByVeinConsensus(new ArrayList<>(found), gtnhVeins,
                overworldVeins, overworldTotalWeight, overworldChance);
    }

    /**
     * GTNH 2.9.x {@code GregTech.cfg} 默认配置 {@code oreveinMaxPlacementAttempts = 8}，且海洋/峡谷空气高度重掷
     * 或邻格巨型矿脉（size=32..48）边缘渗入空矿格可能产生少量离群观测。
     * 选取按中心矿石块数降序排列的前 {@code maxTop} 条高置信主世界矿脉并执行 {@code >= 70%} 共识校验，
     * 在保持约 45 bits 假阳性过滤能力的同时，对地形空气重掷与邻格渗入具有强鲁棒性。
     */
    private static List<GtnhVeinObs> prepareConsensusOverworldVeins(List<GtnhVeinObs> gtnhVeins, int maxTop) {
        if (gtnhVeins == null || gtnhVeins.isEmpty()) {
            return Collections.emptyList();
        }
        List<GtnhVeinObs> ow = new ArrayList<>();
        for (int i = 0, n = gtnhVeins.size(); i < n; i++) {
            GtnhVeinObs vo = gtnhVeins.get(i);
            if (vo != null && vo.dimId == 0) {
                ow.add(vo);
            }
        }
        if (ow.isEmpty()) {
            return Collections.emptyList();
        }
        ow.sort((a, b) -> Integer.compare(b.matchedOreBlocks, a.matchedOreBlocks));
        List<GtnhVeinObs> top = new ArrayList<>(Math.min(maxTop, ow.size()));
        for (int i = 0, n = ow.size(); i < n && top.size() < maxTop; i++) {
            GtnhVeinObs cand = ow.get(i);
            boolean duplicateCell = false;
            for (int j = 0; j < top.size(); j++) {
                GtnhVeinObs ex = top.get(j);
                if (ex.oreseedX == cand.oreseedX && ex.oreseedZ == cand.oreseedZ) {
                    duplicateCell = true;
                    break;
                }
            }
            if (!duplicateCell) {
                top.add(cand);
            }
        }
        return top;
    }

    /** 返回候选 {@code s48} 在 {@code [0 .. maxAttempts - 1]} 内首次匹配观测矿脉名称与高度带的尝试序号（未匹配返回 {@code -1}）。 */
    private static int matchingGtnhVeinAttempt(long s48, GtnhVeinObs obs, List<VeinDef> dimVeins,
                                               int totalWeight, int oreVeinChance, int maxAttempts) {
        if (dimVeins == null || dimVeins.isEmpty() || totalWeight <= 0) return 0;
        long oreveinSeed = GtnhOreSimMath.computeOreVeinSeed(s48, obs.dimId, obs.oreseedX, obs.oreseedZ);
        if (!GtnhOreSimMath.rollChancePasses(oreveinSeed, oreVeinChance)) {
            return -1;
        }
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(
                    oreveinSeed, attempt, dimVeins, totalWeight, obs.oreseedX, obs.oreseedZ);
            if (roll == null) break;
            if (!roll.vein.internalName.equals(obs.veinInternalName)) {
                continue;
            }
            int rollMinY = roll.veinMinY - 1;
            int rollMaxY = roll.veinMinY + 7;
            if (obs.observedMaxY >= rollMinY && obs.observedMinY <= rollMaxY) {
                return attempt;
            }
        }
        return -1;
    }

    /** 校验候选 {@code s48} 在高置信主世界矿脉集上是否同时满足总体命中率（{@code >=70%}）与首轮/次轮高优命中率（{@code >=40%}）共识门槛。 */
    private static boolean matchesConsensusOverworldVeins(long s48,
                                                          List<GtnhVeinObs> topVeins,
                                                          List<VeinDef> overworldVeins,
                                                          int overworldTotalWeight,
                                                          int overworldChance) {
        int m = topVeins.size();
        if (m == 0) return true;
        int minRequiredTotal = (m <= 2) ? m : Math.max(2, (int) Math.ceil(m * 0.70));
        int minRequiredPrimary = (m <= 2) ? 1 : Math.max(1, (int) Math.ceil(m * 0.40));
        int matchedTotal = 0;
        int matchedPrimary = 0;
        for (int i = 0; i < m; i++) {
            int att = matchingGtnhVeinAttempt(
                    s48, topVeins.get(i), overworldVeins, overworldTotalWeight, overworldChance, 8);
            if (att >= 0) {
                matchedTotal++;
                if (att <= 1) {
                    matchedPrimary++;
                }
                if (matchedTotal >= minRequiredTotal && matchedPrimary >= minRequiredPrimary) {
                    return true;
                }
            }
            int remaining = m - i - 1;
            if (matchedTotal + remaining < minRequiredTotal || matchedPrimary + remaining < minRequiredPrimary) {
                return false;
            }
        }
        return matchedTotal >= minRequiredTotal && matchedPrimary >= minRequiredPrimary;
    }

    /** 按全量主世界矿脉共识得分对多个幸存 {@code S48} 候选值降序排列，确保真实世界种子排在首位。 */
    private static List<Long> rankCandidatesByVeinConsensus(List<Long> candidates,
                                                            List<GtnhVeinObs> allVeins,
                                                            List<VeinDef> overworldVeins,
                                                            int overworldTotalWeight,
                                                            int overworldChance) {
        if (candidates.size() <= 1 || allVeins == null || allVeins.isEmpty()
                || overworldVeins == null || overworldVeins.isEmpty()) {
            return candidates;
        }
        candidates.sort((a, b) -> Integer.compare(
                scoreOverworldVeins(b, allVeins, overworldVeins, overworldTotalWeight, overworldChance),
                scoreOverworldVeins(a, allVeins, overworldVeins, overworldTotalWeight, overworldChance)));
        return candidates;
    }

    /** 计算候选 {@code s48} 在全量主世界矿脉观测上的加权共识分（首掷命中 +10，次掷 +7，后续重掷 +3）。 */
    private static int scoreOverworldVeins(long s48,
                                           List<GtnhVeinObs> allVeins,
                                           List<VeinDef> overworldVeins,
                                           int overworldTotalWeight,
                                           int overworldChance) {
        int score = 0;
        for (int i = 0, n = allVeins.size(); i < n; i++) {
            GtnhVeinObs vo = allVeins.get(i);
            if (vo == null || vo.dimId != 0) continue;
            int att = matchingGtnhVeinAttempt(s48, vo, overworldVeins, overworldTotalWeight, overworldChance, 8);
            if (att == 0) score += 10;
            else if (att == 1) score += 7;
            else if (att > 1) score += 3;
        }
        return score;
    }

    /**
     * 阶段 3：遍历全部 65,536 个高 16 位前缀并调用调用方提供的 64 位断言（生物群系 / 地下油田），
     * 将 48 位结构种子提升还原为完整的 64 位世界种子。
     */
    public static List<Long> lift48To64(long structureSeed48, LongPredicate verifier64,
                                        AtomicBoolean cancelled, int maxResults) {
        long s48 = structureSeed48 & MASK_48;
        CopyOnWriteArrayList<Long> results = new CopyOnWriteArrayList<>();

        IntStream.range(0, 65536).parallel().forEach(upper16 -> {
            if (cancelled != null && cancelled.get()) return;
            if (results.size() >= maxResults) return;
            long candidate = (((long) upper16) << 48) | s48;
            if (verifier64.test(candidate)) {
                results.add(candidate);
            }
        });

        return new ArrayList<>(results);
    }

    /** 基于具体观测到的 GTNH 结构类型与矿脉样本精确计算总约束信息熵（比特）。 */
    public static double estimateConstraintBits(List<StructureObs> structures, List<GtnhVeinObs> gtnhVeins) {
        double bits = 0.0;
        if (structures != null) {
            for (int i = 0, n = structures.size(); i < n; i++) {
                StructureObs s = structures.get(i);
                if (s != null) bits += s.entropyBits();
            }
        }
        if (gtnhVeins != null) {
            bits += gtnhVeins.size() * 6.5;
        }
        return bits;
    }

    /** 兼容旧版按数量估算总信息熵比特数的辅助接口。 */
    public static double estimateConstraintBits(int structureCount, int gtnhVeinCount) {
        return structureCount * 8.643856 + gtnhVeinCount * 6.5;
    }

    /** 检查观测列表中是否包含至少 1 个支持低位同余锚定的网格结构（如 GTNH 村庄 / 雪屋 / Witchery 柳条人等）。 */
    public static boolean hasLowBitAnchor(List<StructureObs> structures) {
        if (structures == null) return false;
        for (int i = 0, n = structures.size(); i < n; i++) {
            StructureObs s = structures.get(i);
            if (s != null && s.isLowBitAnchor()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断当前收集的 GTNH 结构与矿脉观测是否足以启动高速 48 位种子反推：
     * <ul>
     *   <li>必须包含至少 1 个低位锚点结构（GTNH 现代村庄 / GTNH 雪屋 / Witchery 柳条人 / 原版神殿）；</li>
     *   <li>若已有 &gt;= 2 个结构（例如 2 个 GTNH 村庄，或 1 个村庄 + 1 个 LootGames 地牢/AE2 陨石），总信息熵 &gt;= 24 bits 即可；</li>
     *   <li>若仅有 1 个低位锚点结构（例如仅找到 1 个 GTNH 村庄 / 雪屋 / Witchery 柳条人），搭配周围 GTNH 矿脉使总信息熵 &gt;= 34 bits（约 4 条矿脉）即可直接反推！</li>
     * </ul>
     */
    public static boolean isReadyToCrack(List<StructureObs> structures, List<GtnhVeinObs> gtnhVeins) {
        if (!hasLowBitAnchor(structures)) return false;
        double bits = estimateConstraintBits(structures, gtnhVeins);
        if (structures.size() >= 2) {
            return bits >= 24.0;
        }
        return bits >= 34.0;
    }
}
