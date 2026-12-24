package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.math.LegacyVeinPool;
import com.gtnhrts.features.mining.math.PureFnv1a64;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GeneratorKind;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;
import java.util.stream.IntStream;

/**
 * 纯无头（Headless）GTNH 2.9.x + Minecraft 1.7.10 种子反推（SeedCracker）数学求解器。
 *
 * <p>只根据结构坐标筛低位和枚举 S48。每个匹配全部结构的候选交给核验器，
 * 不按矿脉得分排序。完整种子还需要兼容的群系生成器核验高 16 位。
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
     * 生成矿种一致、能够覆盖观测高度的 GTNH 矿脉。
     */
    public static boolean matchesGtnhVein(long s48, GtnhVeinObs obs, List<VeinDef> dimVeins,
                                          int totalWeight, int oreVeinChance, int maxAttempts) {
        if (dimVeins == null || dimVeins.isEmpty() || totalWeight <= 0) return true;
        return evidence(s48, List.of(obs), dimVeins, totalWeight, oreVeinChance, maxAttempts).matched() == 1;
    }

    // GT 矿层共九格。forPool 对不限制高度的矿池用整个世界高度表示只核验矿种。
    public static boolean coversLayer(int veinMinY, int low, int high) {
        return (low == 0 && high == 255) || (low >= veinMinY - 1 && high <= veinMinY + 7);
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

    /** 兼容原有的主世界调用。矿脉仅核验已经满足全部结构的候选。 */
    public static List<Long> crackStructureSeeds48(List<StructureObs> structures, List<GtnhVeinObs> veins,
                                                   List<VeinDef> pool, int weight, int chance,
                                                   int upperStart, int upperEndExclusive, int maxResults,
                                                   AtomicBoolean cancelled, AtomicLong checked, AtomicLong total) {
        if (!isReadyToCrack(structures)) return List.of();
        var samples = veins == null ? List.<GtnhVeinObs>of()
                : veins.stream().filter(v -> VeinEvidence.usable(v, 0, true)).distinct().toList();
        return crackStructureSeeds48(structures, verifier(samples, pool, weight, chance, 8),
                upperStart, upperEndExclusive, maxResults, cancelled, checked, total);
    }

    static List<Long> crackStructureSeeds48(List<StructureObs> structures, LongPredicate verify,
                                             int upperStart, int upperEndExclusive, int maxResults,
                                             AtomicBoolean cancelled, AtomicLong checkedCounter, AtomicLong totalWorkOut) {
        structures = validStructures(structures);
        if (!isReadyToCrack(structures) || maxResults < 1) return List.of();
        int[] validLow20 = findValidLow20(structures);
        if (validLow20.length == 0) {
            return Collections.emptyList();
        }

        return searchStructures(structures, validLow20, verify,
                upperStart, upperEndExclusive, maxResults, cancelled, checkedCounter, totalWorkOut);
    }

    /** 只重试排除一条自动观测后仍有足够约束的组合。限制额外计算量，避免退化为无锚点穷举。 */
    static List<Long> retryOneOutlier(List<StructureObs> structures, List<StructureObs> automatic,
                                       LongPredicate verify,
                                       AtomicBoolean cancelled, AtomicLong checked, AtomicLong total) {
        var found = new java.util.LinkedHashSet<Long>();
        long budget = 12_000_000_000L;
        int limit = SeedResolution.MAX_CANDIDATES + 1;
        for (StructureObs omit : automatic) {
            if (cancelled.get()) return List.of();
            var subset = new ArrayList<>(structures);
            if (!subset.remove(omit) || !isReadyToCrack(subset)) continue;
            long cost = subset.stream().mapToLong(GtnhSeedCrackerMath::estimatedCrtStepsPerLow20).min().orElse(Long.MAX_VALUE);
            if (cost > budget) continue;
            int[] low = findValidLow20(subset);
            if (low.length == 0 || low.length > budget / cost) continue;
            budget -= cost * low.length;
            checked.set(0);
            var matches = searchStructures(subset, low, verify,
                    0, 1 << 28, limit, cancelled, checked, total);
            found.addAll(matches);
            if (found.size() >= limit) break;
        }
        return List.copyOf(found);
    }

    private static List<Long> searchStructures(List<StructureObs> structures, int[] validLow20,
                                                LongPredicate verify, int upperStart, int upperEndExclusive,
                                                int maxResults, AtomicBoolean cancelled, AtomicLong checkedCounter,
                                                AtomicLong totalWorkOut) {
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
            return crackWithAnchorCrtStepper(ordered, validLow20, verify, maxResults, cancelled, checkedCounter, totalWorkOut);
        }

        return crackWithUpperWindowScan(ordered, validLow20, verify, uStart, uEnd, maxResults,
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

    // LootGames 的菱形网格在第二个 X 偏移上可能同时接受相邻的两个 Z 偏移。
    private record CrtBranch(int x, int z, boolean adjacentZ) {}

    /**
     * 全量 48 位空间的高性能多锚点 CRT 线性步进求解器：
     * 支持将 {@code AE2 原点陨石 (lcm=4536)}、{@code LootGames 地牢 (lcm=296)} 或 {@code GTNH 村庄 (lcm=40)}
     * 作为高步长主步进器，内层采用左移 16 位免掩码 64 位寄存器溢出步进与无除法 Granlund-Montgomery 比较。
     */
    private static List<Long> crackWithAnchorCrtStepper(List<StructureObs> ordered,
                                                        int[] validLow20,
                                                        LongPredicate verify,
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
        final CrtBranch[] branches;
        if (anchor.type.kind == GeneratorKind.AE2_METEORITE_GRID) {
            int gridSize = Math.max(80, anchor.spacing);
            int margin = Math.max(1, gridSize / 10);
            c0 = 0L;
            anchorMult = LCG_MULT_3;
            anchorAdd = LCG_ADD_3;
            anchorInvMult = INV_LCG_MULT_3;
            branches = new CrtBranch[]{new CrtBranch(anchor.blockX - margin, anchor.blockZ - margin, false)};
        } else {
            anchorMult = LCG_MULT;
            anchorAdd = LCG_ADD;
            anchorInvMult = INV_LCG_MULT;
            if (anchor.type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
                c0 = ((long) anchor.regionX + (long) (anchor.regionZ << 14)) & MASK_48;
                int u = anchor.offsetX - 3;
                int v = anchor.offsetZ - 3;
                CrtBranch direct = new CrtBranch(u, v, false);
                branches = u > 0 && u < bound0
                        ? new CrtBranch[]{direct, new CrtBranch(u - 1, Math.max(0, v - 1), v > 0)}
                        : new CrtBranch[]{direct};
            } else {
                c0 = ((long) anchor.regionX * REGION_X_MULT + (long) anchor.regionZ * REGION_Z_MULT + anchor.type.salt) & MASK_48;
                branches = new CrtBranch[]{new CrtBranch(anchor.offsetX, anchor.offsetZ, false)};
            }
        }

        final CompiledFilter[] filters = new CompiledFilter[Math.max(0, ordered.size() - 1)];
        for (int i = 1; i < ordered.size(); i++) {
            filters[i - 1] = new CompiledFilter(ordered.get(i));
        }

        final long approxStepsPerLow = (((1L << 31) + lcm0 - 1L) / lcm0) * branches.length;
        if (totalWorkOut != null) {
            totalWorkOut.set(Math.max(1L, (long) validLow20.length * approxStepsPerLow));
        }

        var collector = new CandidateCollector(maxResults, verify);
        var ctx = new CrtSearchContext(anchor, c0, anchorAdd, anchorInvMult, step2, filters, collector);

        // 低位候选充足时按候选分工，否则把同一候选拆成多段。每个分支只解一次同余方程。
        boolean split = validLow20.length < 32;
        IntStream lows = java.util.Arrays.stream(validLow20);
        (split ? lows : lows.parallel()).forEach(low20 -> {
            if ((cancelled != null && cancelled.get()) || collector.shouldStop()) return;
            long state0Low = ((c0 + (low20 & MASK_20)) ^ LCG_MULT) & MASK_20;
            long state1Low = (state0Low * anchorMult + anchorAdd) & MASK_20;
            int b3 = (int) (state1Low >>> 17);
            for (CrtBranch branch : branches) {
                if ((cancelled != null && cancelled.get()) || collector.shouldStop()) return;
                int r0 = findCrtResidue(branch.x(), b3, bound0, gcd0, lcm0);
                if (r0 < 0) continue;
                long firstState = ((long) r0 << 17) | (state1Low & 0x1FFFFL);
                int total = (int) (((1L << 31) - 1L - r0) / lcm0 + 1L);
                if (!split) {
                    scanCrtRange(ctx, branch, step1, step2, firstState, total, cancelled, checkedCounter);
                    continue;
                }
                int sliceSize = 1 << 16;
                int slices = (total + sliceSize - 1) / sliceSize;
                IntStream.range(0, slices).parallel().forEach(slice -> {
                    int start = slice * sliceSize;
                    scanCrtRange(ctx, branch, step1, step2, firstState + start * step1,
                            Math.min(sliceSize, total - start), cancelled, checkedCounter);
                });
            }
        });
        return collector.results();
    }

    /** 同一轮搜索的分片共享索引、结构过滤器与结果收集器。 */
    private static final class CrtSearchContext {
        final StructureObs anchor;
        final long c0;
        final long anchorAdd;
        final long anchorInvMult;
        final CrtStepIndex stepIndex;
        final CompiledFilter filter0;
        final CompiledFilter[] filters;
        final CandidateCollector collector;

        CrtSearchContext(StructureObs anchor, long c0, long anchorAdd, long anchorInvMult, long step2,
                         CompiledFilter[] filters, CandidateCollector collector) {
            this.anchor = anchor;
            // 步长低 17 位为零，第二次随机数的高 31 位也按固定增量循环。
            int bound = anchor.offsetRange;
            this.stepIndex = bound == 37 || bound == 567 ? new CrtStepIndex(bound, (int) (step2 >>> 17)) : null;
            this.c0 = c0;
            this.anchorAdd = anchorAdd;
            this.anchorInvMult = anchorInvMult;
            this.filter0 = filters.length > 0 ? filters[0] : null;
            this.filters = filters;
            this.collector = collector;
        }
    }

    public enum VeinCheck { MATCH, NO_VEIN, WRONG_ORE, WRONG_HEIGHT }

    record Finding(GtnhVeinObs sample, VeinCheck reason, boolean early) {
        // 矿点 equals 只按区块比较。重扫后不能把旧矿种或高度的结论贴到新观测上。
        boolean describes(GtnhVeinObs current) {
            return sample.equals(current) && sample.veinInternalName.equals(current.veinInternalName)
                    && (sample.observedMinY == 0 && sample.observedMaxY == 255
                        || sample.observedMinY == current.observedMinY && sample.observedMaxY == current.observedMaxY);
        }
    }

    private record Attempts(int current, int xor, int global) {
        static final Attempts MISS = new Attempts(-1, -1, -1);

        int forRule(PlacementRule rule) {
            return switch (rule) {
                case CURRENT -> current;
                case LEGACY_XOR -> xor;
                case GT_284 -> global;
            };
        }
    }

    /** 将矿种对应的累计权重区间和矿点坐标预先算好，供多个结构候选复用。 */
    private static final class CompiledVeinObs {
        final GtnhVeinObs sample;
        final long coordXor;
        final int weightStart;
        final int weightEnd;
        final VeinDef vein;
        final LegacyVeinPool legacy;
        final int layerMinY;
        final int yRange;
        final int obsMinY;
        final int obsMaxY;

        CompiledVeinObs(GtnhVeinObs sample, long coordXor, int weightStart, int weightEnd, VeinDef vein,
                        LegacyVeinPool legacy, int layerMinY, int yRange) {
            this.sample = sample;
            this.coordXor = coordXor;
            this.weightStart = weightStart;
            this.weightEnd = weightEnd;
            this.vein = vein;
            this.legacy = legacy;
            this.layerMinY = layerMinY;
            this.yRange = yRange;
            this.obsMinY = sample.observedMinY;
            this.obsMaxY = sample.observedMaxY;
        }

        // drawn 仅用于失败后的逐点解释。正常校验不创建诊断对象。
        Attempts matchingAttempts(long s48, int totalWeight, int oreVeinChance, int maxAttempts,
                                  EnumSet<PlacementRule> drawn) {
            long oreveinSeed = (s48 << 16) ^ coordXor;
            if (xstrFirstInt(oreveinSeed, 100) >= oreVeinChance) {
                return Attempts.MISS;
            }
            // 两种 XOR 放矿共用一次高度判断。无高度信息的维度只沿用现行规则。
            boolean xorHeight = !(obsMinY == 0 && obsMaxY == 255)
                    && coversLayer(layerMinY + xstrFirstInt(oreveinSeed ^ vein.primaryId, yRange), obsMinY, obsMaxY);
            int current = -1, xor = -1, global = -1;
            long hBase = PureFnv1a64.hashStep(
                    PureFnv1a64.INITIAL_STATE, oreveinSeed);
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                long h = PureFnv1a64.hashStep(hBase, attempt);
                int r = xstrFirstInt(h, totalWeight);
                if (r < weightStart || r >= weightEnd) {
                    continue;
                }
                if (drawn != null) {
                    drawn.add(PlacementRule.CURRENT);
                    if (obsMinY != 0 || obsMaxY != 255) drawn.add(PlacementRule.LEGACY_XOR);
                }
                if (xorHeight && xor < 0) xor = attempt;
                long placementSeed = PureFnv1a64.hashStep(h, vein.primaryId);
                int veinMinY = layerMinY + xstrFirstInt(placementSeed, yRange);
                if (coversLayer(veinMinY, obsMinY, obsMaxY)) {
                    current = attempt;
                    break;
                }
            }
            if (legacy != null && (xorHeight || (drawn != null && (obsMinY != 0 || obsMaxY != 255)))) {
                var draws = legacy.new Draws(oreveinSeed);
                for (int i = 0; i < maxAttempts; i++) {
                    VeinDef selected = draws.next();
                    if (selected == null) break;
                    if (selected == vein) {
                        if (drawn != null) drawn.add(PlacementRule.GT_284);
                        if (xorHeight) global = i;
                        break;
                    }
                }
            }
            return current < 0 && xor < 0 && global < 0 ? Attempts.MISS : new Attempts(current, xor, global);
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

    /** 将当前维度矿脉观测列表预编译为累计权重命中区间 {@code [wStart, wEnd)} 与坐标异或常量数组，实现热路径 {@code O(1)} 无锁矿脉匹配。 */
    private static CompiledVeinObs[] compileVeins(List<GtnhVeinObs> obsList, List<VeinDef> dimVeins) {
        if (obsList == null || obsList.isEmpty() || dimVeins == null || dimVeins.isEmpty()) {
            return new CompiledVeinObs[0];
        }
        List<CompiledVeinObs> out = new ArrayList<>(obsList.size());
        LegacyVeinPool legacy = new LegacyVeinPool(dimVeins);
        for (GtnhVeinObs vo : new LinkedHashSet<>(obsList)) {
            if (vo == null) continue;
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
            out.add(new CompiledVeinObs(vo, coordXor, wStart, wStart + matchedDef.weight,
                    matchedDef, LegacyVeinPool.supports(vo.dimId) ? legacy : null,
                    matchedDef.minY, yRange));
        }
        return out.toArray(new CompiledVeinObs[0]);
    }

    /** 用同一组抽取结果解释未通过的样本，避免重新走另一套放矿逻辑。 */
    static Map<GtnhVeinObs, Finding> diagnose(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool,
                                             int weight, int chance, int attempts, PlacementRule required) {
        var results = new LinkedHashMap<GtnhVeinObs, Finding>();
        var rules = required == null ? EnumSet.allOf(PlacementRule.class) : EnumSet.of(required);
        for (var check : compileVeins(samples, pool)) {
            var drawn = EnumSet.noneOf(PlacementRule.class);
            Attempts hits = check.matchingAttempts(seed, weight, chance, attempts, drawn);
            drawn.retainAll(rules);
            VeinCheck reason = xstrFirstInt((seed << 16) ^ check.coordXor, 100) >= chance
                    ? VeinCheck.NO_VEIN : drawn.isEmpty() ? VeinCheck.WRONG_ORE : VeinCheck.WRONG_HEIGHT;
            boolean early = false;
            for (PlacementRule rule : drawn) {
                int hit = hits.forRule(rule);
                if (hit < 0) continue;
                reason = VeinCheck.MATCH;
                early |= hit <= 1;
            }
            results.put(check.sample, new Finding(check.sample, reason, early));
        }
        for (var sample : samples) {
            if (sample != null && !results.containsKey(sample))
                results.put(sample, new Finding(sample, VeinCheck.WRONG_ORE, false));
        }
        return results;
    }

    private static final class Votes {
        int matched, early;

        void add(int attempt) {
            if (attempt < 0) return;
            matched++;
            if (attempt <= 1) early++;
        }

        boolean passes(int checked) {
            return matched >= VeinEvidence.requiredMatches(checked) && (matched == checked || early * 10 >= checked * 4);
        }

        boolean betterThan(Votes other, int checked) {
            if (passes(checked) != other.passes(checked)) return passes(checked);
            return matched > other.matched || (matched == other.matched && early > other.early);
        }
    }

    /** 沿用 XuRainbow (#42) 的单点单票原则。小样本须由同一规则解释，不能逐点挑选巧合。 */
    private static VeinEvidence score(long seed, CompiledVeinObs[] checks, int weight, int chance,
                                      int attempts, boolean strict, LongConsumer lateMatch) {
        Votes current = new Votes(), xor = new Votes(), global = new Votes(), union = new Votes();
        int misses = 0;
        for (var check : checks) {
            Attempts hits = check.matchingAttempts(seed, weight, chance, attempts, null);
            if (hits == Attempts.MISS) {
                if (strict && ++misses > checks.length * 3 / 10) return VeinEvidence.NONE;
                continue;
            }
            current.add(hits.current);
            xor.add(hits.xor);
            global.add(hits.global);
            union.matched++;
            if ((hits.current >= 0 && hits.current <= 1) || (hits.xor >= 0 && hits.xor <= 1)
                    || (hits.global >= 0 && hits.global <= 1)) union.early++;
        }
        Votes best = current;
        PlacementRule rule = PlacementRule.CURRENT;
        if (xor.betterThan(best, checks.length)) {
            best = xor;
            rule = PlacementRule.LEGACY_XOR;
        }
        if (global.betterThan(best, checks.length)) {
            best = global;
            rule = PlacementRule.GT_284;
        }
        Votes accepted = VeinEvidence.allowMixed(checks.length) ? union : best;
        if (strict && !accepted.passes(checks.length)) {
            if (lateMatch != null && VeinEvidence.allowMixed(checks.length)
                    && accepted.matched >= VeinEvidence.requiredMatches(checks.length)) lateMatch.accept(seed);
            return VeinEvidence.NONE;
        }
        return new VeinEvidence(accepted.matched, checks.length, rule);
    }

    static VeinEvidence evidence(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool, int weight,
                                 int chance, int attempts) {
        return score(seed, compileVeins(samples, pool), weight, chance, attempts, false, null);
    }

    /** 只返回通过或不通过。矿点不足时保留结构候选，交给群系或最终现场核验。 */
    static LongPredicate verifier(List<GtnhVeinObs> samples, List<VeinDef> pool, int weight, int chance, int attempts) {
        return verifier(samples, pool, weight, chance, attempts, null);
    }

    static LongPredicate verifier(List<GtnhVeinObs> samples, List<VeinDef> pool, int weight, int chance, int attempts,
                                  LongConsumer lateMatch) {
        CompiledVeinObs[] checks = compileVeins(samples, pool);
        if (checks.length < 2 || weight <= 0 || attempts <= 0) return seed -> true;
        return seed -> score(seed, checks, weight, chance, attempts, true, lateMatch).supportsSeed();
    }

    /** 有多个解时保留歧义。达到调用者设置的截断标记后停止。 */
    private static final class CandidateCollector {
        private final int limit;
        private final LongPredicate verify;
        private final LinkedHashSet<Long> seeds = new LinkedHashSet<>();
        private volatile boolean full;

        CandidateCollector(int limit, LongPredicate verify) {
            this.limit = limit;
            this.verify = verify;
        }

        boolean shouldStop() { return full; }

        void offer(long candidate) {
            if (full || !verify.test(candidate)) return;
            synchronized (this) {
                if (!full) {
                    seeds.add(candidate);
                    full = seeds.size() >= limit;
                }
            }
        }

        synchronized List<Long> results() { return List.copyOf(seeds); }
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

    /** 扫描一段等步长候选。稀疏余数查表，密集余数用乘法逆元直接过滤。 */
    private static void scanCrtRange(CrtSearchContext ctx, CrtBranch branch, long step1, long step2,
                                     long baseState1, int end, AtomicBoolean cancelled, AtomicLong checkedCounter) {
        final int bound0 = ctx.anchor.offsetRange;
        final int uniformFactor = ctx.anchor.type.kind == GeneratorKind.MAPGEN_UNIFORM ? bound0 / gcd(bound0, 8) : 0;
        final int offZ0 = branch.z();
        long state2Shifted = ((baseState1 * LCG_MULT + LCG_ADD) & MASK_48) << 16;
        final long step2Shifted = step2 << 16;
        final CandidateCollector collector = ctx.collector;
        final int blockSize = 1 << 18;

        for (int blockStart = 0; blockStart < end; blockStart += blockSize) {
            if ((cancelled != null && cancelled.get()) || collector.shouldStop()) {
                return;
            }
            int blockEnd = Math.min(end, blockStart + blockSize);

            if (ctx.stepIndex != null) {
                for (int k = blockStart; k < blockEnd; k += CrtStepIndex.SIZE) {
                    long firstState = baseState1 + k * step1;
                    int first = (int) (((firstState * LCG_MULT + LCG_ADD) & MASK_48) >>> 17);
                    int count = Math.min(CrtStepIndex.SIZE, blockEnd - k);
                    java.util.function.IntConsumer visit = offset -> {
                        long state = firstState + offset * step1;
                        int bits2 = (int) (((state * LCG_MULT + LCG_ADD) & MASK_48) >>> 17);
                        verifyAndCollectCandidate(state, bits2, ctx);
                    };
                    ctx.stepIndex.forEachHit(first, offZ0, count, visit);
                    if (branch.adjacentZ()) ctx.stepIndex.forEachHit(first, offZ0 + 1, count, visit);
                }
            } else if (uniformFactor == 5 && ctx.filter0 != null && ctx.filter0.mode == CompiledFilter.MODE_UNIFORM_MOD5) {
                // 针对「第 1、第 2 个结构均为 GTNH 村庄」的高频热路径直接寄存器内联，免除 96% 的慢路径调用！
                final long c0Local = ctx.c0;
                final long c1Local = ctx.filter0.c;
                final int offX1 = ctx.filter0.offX;
                final int offZ1 = ctx.filter0.offZ;
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED) {
                        long curState1 = baseState1 + k * step1;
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
            } else if (uniformFactor == 5) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV5_32) ^ Integer.MIN_VALUE) <= MAX_Q5_UNSIGNED_SHIFTED) {
                        verifyAndCollectCandidate(baseState1 + k * step1, bits2, ctx);
                    }
                }
            } else if (uniformFactor == 3) {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    if ((((bits2 - offZ0) * INV3_32) ^ Integer.MIN_VALUE) <= MAX_Q3_UNSIGNED_SHIFTED) {
                        verifyAndCollectCandidate(baseState1 + k * step1, bits2, ctx);
                    }
                }
            } else {
                for (int k = blockStart; k < blockEnd; k++, state2Shifted += step2Shifted) {
                    int bits2 = (int) (state2Shifted >>> 33);
                    int z = bits2 % bound0;
                    if (z == offZ0 || (branch.adjacentZ() && z == offZ0 + 1)) {
                        verifyAndCollectCandidate(baseState1 + k * step1, bits2, ctx);
                    }
                }
            }

            if (checkedCounter != null) {
                checkedCounter.addAndGet(blockEnd - blockStart);
            }
        }
    }

    /** 从通过主锚点初筛的 {@code curState1} 乘逆元一步反推候选 {@code s48}，依次执行其余结构快速过滤、边界重验与候选核验。 */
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

        ctx.collector.offer(s48);
    }

    /** 面向局部高位窗口区间 {@code [uStart, uEnd)} 或非 CRT 锚点场景的多线程分片扫描回退求解器。 */
    private static List<Long> crackWithUpperWindowScan(List<StructureObs> ordered,
                                                       int[] validLow20,
                                                       LongPredicate verify,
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

        var found = new CandidateCollector(maxResults, verify);
        final int chunkSize = 1 << 16;
        int numSlices = (int) ((workPerLow + chunkSize - 1) / chunkSize);

        for (int low20 : validLow20) {
            if (cancelled != null && cancelled.get()) break;
            if (found.shouldStop()) break;

            final long lowBits = low20 & MASK_20;
            IntStream.range(0, numSlices).parallel().forEach(slice -> {
                if (cancelled != null && cancelled.get()) return;
                if (found.shouldStop()) return;

                int start = uStart + slice * chunkSize;
                int end = Math.min(uEnd, start + chunkSize);
                long localChecked = 0;

                for (int hi = start; hi < end; hi++) {
                    localChecked++;
                    long s48 = (((long) hi) << 20) | lowBits;

                    boolean structOk = true;
                    // 逐一校验结构，全部匹配后才送交核验。
                    for (int i = 0, n = ordered.size(); i < n; i++) {
                        if (!matchesStructureFull(s48, ordered.get(i))) {
                            structOk = false;
                            break;
                        }
                    }
                    if (!structOk) continue;

                    found.offer(s48);
                    if (found.shouldStop()) break;
                }
                if (checkedCounter != null) {
                    checkedCounter.addAndGet(localChecked);
                }
            });
        }

        return found.results();
    }

    /**
     * 阶段 3：遍历全部 65,536 个高 16 位前缀并使用调用方提供的 64 位断言（生物群系 / 地下油田），
     * 将 48 位结构种子提升还原为完整的 64 位世界种子。
     */
    public static List<Long> lift48To64(long structureSeed48, LongPredicate verifier64,
                                        AtomicBoolean cancelled, int maxResults) {
        long s48 = structureSeed48 & MASK_48;
        // GenLayer 依赖原版的共享 IntCache。高位核验只在当前求解线程上顺序运行。
        List<Long> results = new ArrayList<>();
        for (int upper = 0; upper < 65536 && results.size() < maxResults; upper++) {
            if (cancelled != null && cancelled.get()) break;
            long candidate = ((long) upper << 48) | s48;
            if (verifier64.test(candidate)) results.add(candidate);
        }
        return results;
    }

    /** 去掉重复记录和无效坐标。矿点数和群系数不影响结构求解的启动条件。 */
    public static List<StructureObs> validStructures(List<StructureObs> samples) {
        if (samples == null) return List.of();
        return samples.stream().filter(s -> s != null && s.isValidRegionOffset()).distinct().toList();
    }

    public enum Readiness { NEED_ANCHOR, NEED_MORE, TERRAIN_CONFLICT, READY }

    public static Readiness readiness(List<StructureObs> structures, boolean terrainConflict) {
        if (terrainConflict) return Readiness.TERRAIN_CONFLICT;
        var valid = validStructures(structures);
        if (valid.stream().noneMatch(StructureObs::isLowBitAnchor)) return Readiness.NEED_ANCHOR;
        // 沿用原多结构搜索的最低约束，只按结构本身的生成规则计算。
        return valid.size() >= 2 && valid.stream().mapToDouble(StructureObs::entropyBits).sum() >= 24.0
                ? Readiness.READY : Readiness.NEED_MORE;
    }

    public static boolean isReadyToCrack(List<StructureObs> structures) {
        return readiness(structures, false) == Readiness.READY;
    }
}
