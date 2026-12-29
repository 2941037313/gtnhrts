package com.rtsforeman.legacy.features.mining.seedcracker;

import java.util.List;

import com.rtsforeman.legacy.features.mining.math.GtnhOreSimMath.VeinDef;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.GtnhVeinObs;

/** 用当前维度的矿种和有效高度复核低位候选。分数不能用来打破多个候选的平局。 */
public record VeinEvidence(int matched, int checked) {
    public static final VeinEvidence NONE = new VeinEvidence(0, 0);

    public static VeinEvidence check(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool,
                                     int totalWeight, int chance, int attempts) {
        return check(seed, samples, pool, totalWeight, chance, attempts, 0, true);
    }

    static boolean usable(GtnhVeinObs sample, int dimension, boolean heights) {
        return sample != null && sample.dimId == dimension && sample.matchedOreBlocks >= 24
                && sample.observedMinY <= sample.observedMaxY
                && (!heights || sample.observedMaxY - sample.observedMinY <= 8);
    }

    /** 不限制矿层高度的维度只能核对矿种，保留原始观测供界面查看。 */
    static GtnhVeinObs forPool(GtnhVeinObs sample, boolean heights) {
        return heights ? sample : new GtnhVeinObs(sample.dimId, sample.dimName, sample.oreseedX, sample.oreseedZ,
                sample.veinInternalName, 0, 255, sample.matchedOreBlocks);
    }

    static VeinEvidence check(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool,
                              int totalWeight, int chance, int attempts, int dimension, boolean heights) {
        if (pool.isEmpty() || totalWeight <= 0 || attempts <= 0) return NONE;
        return checkPrepared(seed, samples.stream().filter(v -> usable(v, dimension, heights)).distinct()
                .map(v -> forPool(v, heights)).toList(), pool, totalWeight, chance, attempts);
    }

    static VeinEvidence checkPrepared(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool,
                                      int totalWeight, int chance, int attempts) {
        if (attempts <= 0) return NONE;
        int matched = 0;
        for (var sample : samples) {
            if (GtnhSeedCrackerMath.matchesGtnhVein(seed, sample, pool, totalWeight, chance, attempts)) matched++;
        }
        return new VeinEvidence(matched, samples.size());
    }

    // 一格可能混入邻矿。至少两格匹配，且沿用求解器的 70% 共识阈值。
    public boolean supportsSeed() {
        return matched >= 2 && matched * 10 >= checked * 7;
    }

    public boolean contradictsSeed() {
        return checked >= 3 && matched * 2 < checked;
    }
}
