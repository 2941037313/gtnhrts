package com.gtnhrts.oresim.seedcracker;

import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.oresim.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.oresim.seedcracker.SeedObservations.StructureObs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;
import java.util.stream.IntStream;

/**
 * 纯无头（Headless）Minecraft 1.7.10 + GTNH 2.9.0 种子反推（SeedCracker）数学求解器。
 *
 * <p>在 Java 48 位线性同余生成器（LCG）上实现 SeedcrackerX 风格的低位结构提升算法：
 * <ol>
 *   <li>阶段 1（低 20 位提升）：对于 1.7.10 的 {@code MapGenScatteredFeature} / {@code MapGenVillage}
 *       （{@code bound = 24 = 8 * 3}），{@code offX % 8} 与 {@code offZ % 8} 严格仅取决于
 *       {@code S48 = worldSeed & 0xFFFFFFFFFFFFL} 的低 20 位。遍历全部 {@code 2^20} 仅需 &lt;5ms，
 *       每个遗迹结构可直接筛掉 63/64 的候选值（例如 4 个结构即可将 1,048,576 压缩至约 1~2 个）。</li>
 *   <li>阶段 2（高 28 位多线程并行搜索）：在 CPU 多核线程间并行扫描 {@code S48} 剩余的高 28 位，
 *       同时校验全部遗迹结构的精确 {@code nextInt(24)} 偏移与 GTNH 2.9.0 矿脉观测约束
 *       （{@code Fnv1a64 + XSTR} 同样严格仅依赖 {@code S48}！）。</li>
 *   <li>阶段 3（高 16 位群系/油田提升）：对每个幸存的 {@code S48} 遍历全部 65,536 种高 16 位扩展，
 *       结合 64 位验证器（1.7.10 {@code GenLayer} 生物群系 / 地下石油）还原出精确的完整 64 位世界种子。</li>
 * </ol>
 */
public final class GtnhSeedCrackerMath {
    public static final long LCG_MULT = 0x5DEECE66DL;
    public static final long LCG_ADD = 0xBL;
    public static final long MASK_48 = (1L << 48) - 1L;
    public static final long MASK_20 = (1L << 20) - 1L;

    /** 原版 1.7.10 MapGenStructure 区域坐标随机盐乘数常量。 */
    public static final long REGION_X_MULT = 341873128712L;
    public static final long REGION_Z_MULT = 132897987541L;

    private GtnhSeedCrackerMath() {}

    /**
     * 给定 48 位结构种子，计算原版 1.7.10 {@code MapGenScatteredFeature} / {@code MapGenVillage}
     * 在区域 {@code (regionX, regionZ)} 内生成的精确区块坐标。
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

    /** 精确复现非 2 的幂上限（如 24）下的 {@code java.util.Random.nextInt(int bound)}。 */
    private static long nextIntState(long state, int bound, int[] outVal, int idx) {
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

    /** 快速校验一个完整 48 位结构种子是否匹配单条 1.7.10 遗迹结构观测记录。 */
    public static boolean matchesStructureFull(long s48, StructureObs obs) {
        long seed = (long) obs.regionX * REGION_X_MULT
                + (long) obs.regionZ * REGION_Z_MULT
                + s48
                + obs.type.salt;
        long state = (seed ^ LCG_MULT) & MASK_48;

        int bound = obs.type.offsetRange;
        int valX;
        while (true) {
            state = (state * LCG_MULT + LCG_ADD) & MASK_48;
            int bits = (int) (state >>> 17);
            valX = bits % bound;
            if (bits - valX + (bound - 1) >= 0) break;
        }
        if (valX != obs.offsetX) return false;

        int valZ;
        while (true) {
            state = (state * LCG_MULT + LCG_ADD) & MASK_48;
            int bits = (int) (state >>> 17);
            valZ = bits % bound;
            if (bits - valZ + (bound - 1) >= 0) break;
        }
        return valZ == obs.offsetZ;
    }

    /**
     * 针对 {@code bound = 24}（可被 8 整除）的低 20 位同余快速校验。
     * 由于 {@code bits = (state >>> 17)} 且 {@code (bits % 24) % 8 == (bits & 7) == ((state >>> 17) & 7)}，
     * 该同余条件严格仅取决于低 20 位 {@code low20 = s48 & 0xFFFFFL}！
     */
    public static boolean matchesStructureLow20(long low20, StructureObs obs) {
        if ((obs.type.offsetRange & 7) != 0) {
            return true; // 仅可被 8 整除的随机上限 bound 才能无损下沉为低 20 位同余约束
        }
        long seedLow = (((long) obs.regionX * REGION_X_MULT
                + (long) obs.regionZ * REGION_Z_MULT
                + low20
                + obs.type.salt) ^ LCG_MULT) & MASK_20;

        long s1 = (seedLow * LCG_MULT + LCG_ADD) & MASK_20;
        if (((int) (s1 >>> 17) & 7) != (obs.offsetX & 7)) {
            return false;
        }
        long s2 = (s1 * LCG_MULT + LCG_ADD) & MASK_20;
        return ((int) (s2 >>> 17) & 7) == (obs.offsetZ & 7);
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

    /** 阶段 1：找出与所有给定 1.7.10 遗迹结构观测均相容的全部低 20 位候选值。 */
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
     * 阶段 1 + 阶段 2：综合原版 1.7.10 遗迹结构与 GTNH 2.9.0 矿脉观测的完整并行 48 位结构种子搜索。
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
        int[] validLow20 = findValidLow20(structures);
        if (validLow20.length == 0) {
            return Collections.emptyList();
        }

        int uStart = Math.max(0, upperStart);
        int uEnd = Math.min(1 << 28, upperEndExclusive);
        if (uEnd <= uStart) return Collections.emptyList();

        long workPerLow = uEnd - uStart;
        if (totalWorkOut != null) {
            totalWorkOut.set((long) validLow20.length * workPerLow);
        }

        CopyOnWriteArrayList<Long> found = new CopyOnWriteArrayList<>();
        final int chunkSize = 1 << 16; // 每个并行分片扫描 65,536 步
        int numSlices = (int) ((workPerLow + chunkSize - 1) / chunkSize);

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
                    for (int i = 0, n = structures.size(); i < n; i++) {
                        if (!matchesStructureFull(s48, structures.get(i))) {
                            structOk = false;
                            break;
                        }
                    }
                    if (!structOk) continue;

                    boolean veinOk = true;
                    if (gtnhVeins != null && !gtnhVeins.isEmpty() && overworldVeins != null && !overworldVeins.isEmpty()) {
                        for (int i = 0, n = gtnhVeins.size(); i < n; i++) {
                            GtnhVeinObs vo = gtnhVeins.get(i);
                            if (vo.dimId != 0) continue; // 主世界矿脉池过滤
                            if (!matchesGtnhVein(s48, vo, overworldVeins, overworldTotalWeight, overworldChance, 2)) {
                                veinOk = false;
                                break;
                            }
                        }
                    }
                    if (veinOk) {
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

        return new ArrayList<>(found);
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

    /**
     * 估算当前已采集观测数据的总信息熵比特数。
     * 每个 1.7.10 的 32 区块遗迹结构约提供 ~9.17 bit（log2(24*24)），每条观测到的 GTNH 矿脉约提供 ~6.5 bit。
     */
    public static double estimateConstraintBits(int structureCount, int gtnhVeinCount) {
        return structureCount * 9.169925 + gtnhVeinCount * 6.5;
    }
}
