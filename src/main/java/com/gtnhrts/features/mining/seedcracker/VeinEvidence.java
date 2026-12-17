package com.gtnhrts.features.mining.seedcracker;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;

/** 用已扫描的主世界矿种和高度复核低位候选。分数不能用来打破多个候选的平局。 */
public record VeinEvidence(int matched, int checked) {
    public static final VeinEvidence NONE = new VeinEvidence(0, 0);

    public static VeinEvidence check(long seed, List<GtnhVeinObs> samples, List<VeinDef> pool,
                                     int totalWeight, int chance, int attempts) {
        if (pool.isEmpty() || totalWeight <= 0 || attempts <= 0) return NONE;
        int matched = 0;
        Set<Long> cells = new HashSet<>();
        for (GtnhVeinObs sample : samples) {
            if (sample.dimId != 0 || sample.matchedOreBlocks < 24 || sample.observedMinY > sample.observedMaxY
                    || sample.observedMaxY - sample.observedMinY > 8) continue;
            if (!cells.add(GtnhOreSimMath.packChunkPos(sample.oreseedX, sample.oreseedZ))) continue;
            if (GtnhSeedCrackerMath.matchesGtnhVein(seed, sample, pool, totalWeight, chance, attempts)) matched++;
        }
        return new VeinEvidence(matched, cells.size());
    }

    // 一格可能混入邻矿。至少两格匹配，且沿用求解器的 70% 共识阈值。
    public boolean supportsSeed() {
        return matched >= 2 && matched * 10 >= checked * 7;
    }

    public boolean contradictsSeed() {
        return checked >= 3 && matched * 2 < checked;
    }
}
