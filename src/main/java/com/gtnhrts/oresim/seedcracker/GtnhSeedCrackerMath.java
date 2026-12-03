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
 * Pure headless Minecraft 1.7.10 + GTNH 2.9.0 SeedCracker solver.
 *
 * <p>Implements SeedcrackerX-style lower-bit structure lifting on Java's 48-bit LCG:
 * <ol>
 *   <li>Stage 1 (Lower-20-bit Lift): For 1.7.10 {@code MapGenScatteredFeature} / {@code MapGenVillage}
 *       ({@code bound = 24 = 8 * 3}), both {@code offX % 8} and {@code offZ % 8} depend strictly on the
 *       lower 20 bits of {@code S48 = worldSeed & 0xFFFFFFFFFFFFL}. Sweeping {@code 2^20} takes &lt;5ms
 *       and eliminates 64x candidates per structure (e.g. 4 structures reduce 1,048,576 down to ~1-2).</li>
 *   <li>Stage 2 (Upper-28-bit Parallel Search): Sweeps the remaining 28 bits of {@code S48} across CPU
 *       threads, verifying exact {@code nextInt(24)} on all structures AND exact GTNH 2.9.0 ore vein
 *       constraints ({@code Fnv1a64 + XSTR}, which depend exclusively on {@code S48}!).</li>
 *   <li>Stage 3 (Upper-16-bit Biome/Oil Lift): Tests all 65,536 upper-16-bit extensions of each
 *       surviving {@code S48} against a 64-bit verifier (1.7.10 {@code GenLayer} biomes / UndergroundOil)
 *       to recover the exact 64-bit world seed.</li>
 * </ol>
 */
public final class GtnhSeedCrackerMath {
    public static final long LCG_MULT = 0x5DEECE66DL;
    public static final long LCG_ADD = 0xBL;
    public static final long MASK_48 = (1L << 48) - 1L;
    public static final long MASK_20 = (1L << 20) - 1L;

    /** Vanilla 1.7.10 MapGenStructure region coordinate multipliers. */
    public static final long REGION_X_MULT = 341873128712L;
    public static final long REGION_Z_MULT = 132897987541L;

    private GtnhSeedCrackerMath() {}

    /**
     * Exact 1.7.10 {@code MapGenScatteredFeature} / {@code MapGenVillage} chunk position inside
     * region {@code (regionX, regionZ)} for a given 48-bit structure seed.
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

    /** Matches {@code java.util.Random.nextInt(int bound)} for non-power-of-two bounds (e.g. 24). */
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

    /** Fast check of a full 48-bit structure seed against one 1.7.10 structure observation. */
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
     * Lower-20-bit congruence check for {@code bound = 24} (divisible by 8).
     * Because {@code bits = (state >>> 17)} and {@code (bits % 24) % 8 == (bits & 7) == ((state >>> 17) & 7)},
     * this check depends ONLY on {@code low20 = s48 & 0xFFFFFL}!
     */
    public static boolean matchesStructureLow20(long low20, StructureObs obs) {
        if ((obs.type.offsetRange & 7) != 0) {
            return true; // Only divisible-by-8 bounds lift cleanly to 20 bits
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
     * Checks whether a candidate 48-bit seed {@code s48} can produce an observed GTNH ore vein
     * within {@code maxAttempts} (usually 1 or 2) with matching vein name and overlapping Y range.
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
            // Vein occupies Y in [veinMinY - 1 .. veinMinY + 7]
            int rollMinY = roll.veinMinY - 1;
            int rollMaxY = roll.veinMinY + 7;
            if (obs.observedMaxY >= rollMinY && obs.observedMinY <= rollMaxY) {
                return true;
            }
        }
        return false;
    }

    /** Stage 1: Finds all lower-20-bit values consistent with every provided 1.7.10 structure. */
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
     * Stage 1 + Stage 2: Full parallel 48-bit structure seed search combining vanilla 1.7.10 structures
     * and GTNH 2.9.0 ore veins.
     *
     * @param upperStart inclusive start of the 28-bit upper sweep (0 for full search)
     * @param upperEndExclusive exclusive end of the 28-bit upper sweep (1 << 28 for full search)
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
        final int chunkSize = 1 << 16; // 65,536 steps per parallel slice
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
                            if (vo.dimId != 0) continue; // Overworld pool filter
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
     * Stage 3: Lifts a 48-bit structure seed to full 64-bit world seed(s) by sweeping all
     * 65,536 upper-16-bit prefixes against a caller-supplied 64-bit predicate (biomes / underground oil).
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
     * Estimates total constraint entropy bits collected so far.
     * Each 1.7.10 32-chunk structure gives ~9.17 bits (log2(24*24)); each observed GTNH ore vein gives ~6.5 bits.
     */
    public static double estimateConstraintBits(int structureCount, int gtnhVeinCount) {
        return structureCount * 9.169925 + gtnhVeinCount * 6.5;
    }
}
