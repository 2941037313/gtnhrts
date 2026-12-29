package com.rtsforeman.legacy.features.mining;

import java.util.function.IntFunction;
import java.util.function.Predicate;

import com.rtsforeman.legacy.compat.VisualProspectingBridge.Observation;
import com.rtsforeman.legacy.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.rtsforeman.legacy.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.GtnhVeinObs;

/** GT 会在首个高度不适合放矿时重新抽取。探矿记录只确认矿种，同种矿的高度仍需用地形复核。 */
final class VeinPlacementResolver {
    private VeinPlacementResolver() {}

    static VeinRoll choose(int attempts, IntFunction<VeinRoll> generate, Observation observed,
                           Predicate<VeinRoll> fitsTerrain, Predicate<VeinRoll> ruledOut) {
        return choose(attempts, generate, observed, null, fitsTerrain, ruledOut);
    }

    static VeinRoll choose(int attempts, IntFunction<VeinRoll> generate, Observation observed, GtnhVeinObs scan,
                           Predicate<VeinRoll> fitsTerrain, Predicate<VeinRoll> ruledOut) {
        if (observed != null && observed.depleted()) return null;
        // 扫描到的材料也可能来自邻矿。与探矿记录矛盾时以探矿记录为准。
        if (scan != null && observed != null && !observed.veinName().equals(scan.veinInternalName)) scan = null;

        VeinRoll firstCandidate = null;
        for (int i = 0; i < attempts; i++) {
            VeinRoll roll = generate.apply(i);
            if (roll == null) break;
            if (observed != null && !observed.veinName().equals(roll.vein.internalName)) continue;

            // 同种矿可在不同高度连续抽中。与种子核验一样，九层矿带必须容纳全部实测高度。
            if (scan != null && (!scan.veinInternalName.equals(roll.vein.internalName)
                    || !GtnhSeedCrackerMath.coversLayer(roll.veinMinY, scan.observedMinY, scan.observedMaxY))) continue;

            if (firstCandidate == null) firstCandidate = roll;
            if (fitsTerrain == null || fitsTerrain.test(roll)) return roll;
        }
        // 未加载的邻区块使地形检查不完整时保留预测。明确冲突的矿种不能冒充已探明的矿脉。
        if (firstCandidate == null || ruledOut.test(firstCandidate)) return null;
        return firstCandidate;
    }
}
