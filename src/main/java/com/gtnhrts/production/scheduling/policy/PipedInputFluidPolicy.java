package com.gtnhrts.production.scheduling.policy;

import com.gtnhrts.world.BlockPos3;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 常备管道输入流体抵扣与完工清理保留策略（纯 Java 零副作用）。 */
public final class PipedInputFluidPolicy {
    private PipedInputFluidPolicy() {}

    public static Map<String, Integer> allocateStageCreditsForStation(
            Map<BlockPos3, Map<String, Integer>> availableByStationFluid,
            Set<BlockPos3> taintedConflictStations,
            BlockPos3 stationPos,
            Map<String, Integer> stageFluidNeeds) {
        if (availableByStationFluid == null || stationPos == null
                || stageFluidNeeds == null || stageFluidNeeds.isEmpty()) {
            return Collections.emptyMap();
        }
        if (taintedConflictStations != null && taintedConflictStations.contains(stationPos)) {
            return Collections.emptyMap();
        }
        Map<String, Integer> tankMap = availableByStationFluid.get(stationPos);
        if (tankMap == null || tankMap.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Integer> allocated = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> req : stageFluidNeeds.entrySet()) {
            String rawName = req.getKey();
            int needMb = req.getValue() != null ? req.getValue() : 0;
            if (rawName == null || rawName.trim().isEmpty() || needMb <= 0) continue;
            String norm = rawName.trim().toLowerCase(Locale.ROOT);
            boolean hasForeignFluid = false;
            for (Map.Entry<String, Integer> te : tankMap.entrySet()) {
                if (te.getValue() != null && te.getValue() > 0 && !norm.equals(te.getKey())) {
                    hasForeignFluid = true;
                    break;
                }
            }
            if (hasForeignFluid) {
                if (taintedConflictStations != null) {
                    taintedConflictStations.add(stationPos);
                }
                return Collections.emptyMap();
            }
            int avail = Math.max(0, tankMap.getOrDefault(norm, 0));
            if (avail > 0) {
                int credit = Math.min(needMb, avail);
                tankMap.put(norm, avail - credit);
                allocated.put(norm, credit);
            }
        }
        return allocated;
    }

    public static boolean shouldRetainInputTankFluidOnCleanup(int curTankMb,
                                                              int initialStandingMb,
                                                              int pouredByThisRunMb) {
        if (curTankMb <= 0) return true;
        if (pouredByThisRunMb <= 0) return true;
        int safeInitial = Math.max(0, initialStandingMb);
        if (curTankMb <= safeInitial) return true;
        return (long) curTankMb > (long) safeInitial + (long) pouredByThisRunMb;
    }
}
