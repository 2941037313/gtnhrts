package com.gtnhrts.features.mining.seedcracker;

import java.util.List;

import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;

/** 用当前维度的矿种和有效高度复核低位候选。分数不能用来打破多个候选的平局。 */
public record VeinEvidence(int matched, int checked) {
    public static final VeinEvidence NONE = new VeinEvidence(0, 0);

    public static VeinEvidence check(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool,
                                     int totalWeight, int chance, int attempts) {
        return check(seed, samples, pool, totalWeight, chance, attempts, 0, true);
    }

    static boolean usable(GtnhVeinObs sample, int dimension, boolean heights) {
        return sample != null && sample.dimId == dimension && sample.matchedOreBlocks >= 24
                && sample.observedMinY >= 0 && sample.observedMaxY <= 255 && sample.observedMinY <= sample.observedMaxY
                && (!heights || sample.observedMaxY - sample.observedMinY <= 8);
    }

    static boolean possibleLayer(VeinDef vein, int low, int high) {
        // 放矿基准 Y 的最大值为 maxY - 6。九层覆盖 Y - 1 至 Y + 7。
        return low <= high && high - low <= 8 && low >= vein.minY - 1 && high <= vein.maxY + 1;
    }

    static boolean usable(GtnhVeinObs sample, int dimension, boolean heights, VeinDef definition) {
        return definition != null && usable(sample, dimension, heights)
                && (!heights || possibleLayer(definition, sample.observedMinY, sample.observedMaxY));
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

    // 搜索和最终复核使用同一条规则，包括地形引起的后续重试。
    static int requiredMatches(int checked) {
        return Math.max(2, checked - checked * 3 / 10);
    }

    public boolean supportsSeed() {
        return matched >= requiredMatches(checked);
    }

    public boolean contradictsSeed() {
        return checked >= 3 && matched * 2 < checked;
    }
}
