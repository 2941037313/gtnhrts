package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropMutationEdge;
import com.rtsforeman.legacy.world.BlockPos3;
import java.util.*;

/** 不依赖世界的调度规则。作物同时生长，但同一时刻只有一块田能使用玩家。 */
public final class CropBreeding {
    public static final int MAX_GROWTH = 31;

    private CropBreeding() {}

    public static int clampGrowth(int growth) {
        return Math.max(1, Math.min(MAX_GROWTH, growth));
    }

    public static boolean inBounds(CropsFarmZone z, BlockPos3 p) {
        return z != null && p != null && z.containsXZ(p.x, p.z) && p.y >= z.y - 2 && p.y <= z.y + 1;
    }

    public static boolean overlap(CropsFarmZone a, CropsFarmZone b) {
        return a.minX <= b.maxX && b.minX <= a.maxX && a.minZ <= b.maxZ && b.minZ <= a.maxZ
                && Math.abs(a.y - b.y) <= 3;
    }

    public static String bounds(CropsFarmZone z) {
        return z.minX + "," + z.maxX + "," + z.y + "," + z.minZ + "," + z.maxZ
                + "," + (z.underSoilBlock == null ? "" : z.underSoilBlock.canonicalKey());
    }

    /** 建田、补种、仓储取种和收种共用 Gr、Ga、Re 三项下限。 */
    record StatGoal(int growth, int gain, int resistance) {
        StatGoal {
            growth = clampGrowth(growth);
            gain = Math.max(1, Math.min(31, gain));
            resistance = Math.max(1, Math.min(31, resistance));
        }

        int score(int[] stats) {
            return CropsNhPlanner.statScore(stats[0], stats[1], stats[2], growth, gain, resistance);
        }

        boolean accepts(int gr, int ga, int re) {
            return meets(gr, ga, re, growth, gain, resistance);
        }
    }

    public static boolean meets(int gr, int ga, int re, int targetGr, int targetGa, int targetRe) {
        return gr >= Math.max(1, targetGr) && gr <= MAX_GROWTH
                && ga >= Math.max(1, targetGa) && ga <= 31
                && re >= Math.max(1, targetRe) && re <= 31;
    }

    /** 仅派发已具备亲本且不依赖本轮其他产物的步骤。 */
    public static List<CropMutationEdge> ready(List<CropMutationEdge> chain, Set<String> owned, int slots) {
        Set<String> have = new HashSet<>(), assigned = new HashSet<>();
        for (String id : owned) have.add(CropsNhPlanner.normalizeId(id));
        List<CropMutationEdge> result = new ArrayList<>();
        for (CropMutationEdge step : chain) {
            if (result.size() >= slots) break;
            String key = CropsNhPlanner.normalizeId(step.outputCrop);
            if (have.contains(key) || assigned.contains(key)) continue;
            if (step.parents.stream().allMatch(p -> have.contains(CropsNhPlanner.normalizeId(p)))) {
                assigned.add(key);
                result.add(step);
            }
        }
        return result;
    }

    /** 多田共享亲本时，一块田只要已成功种下至少一株，就能自行用园艺铲扩种。 */
    public static boolean spareForOtherFields(int count, int reserved, boolean alreadyPlanted) {
        return alreadyPlanted && count > 0 && count <= Math.max(reserved, 1);
    }

    /** 同种杂交至少要种下两株。只剩一袋时优先种第二株，但不动其他田预留的袋子。 */
    static boolean reserveForCross(int count, int reserved, List<CropsNhPlanner.CropPlotState> plots,
                                   String id, List<String> parents) {
        int planted = 0;
        for (CropsNhPlanner.CropPlotState plot : plots) {
            if (!plot.isEmpty() && !plot.weed && CropsNhPlanner.cropIdMatches(plot.cropId, id)) planted++;
        }
        if (planted == 1 && count > reserved && parents != null && !parents.isEmpty()
                && parents.stream().allMatch(parent -> CropsNhPlanner.cropIdMatches(parent, id))) return false;
        return spareForOtherFields(count, reserved, planted > 0);
    }

    // 种子档案只记录曾经拿到的最佳属性。计算路线时绝不能把历史记录算成库存。
    public static boolean record(Map<String, int[]> best, String crop, int[] stats) {
        int[] old = best.get(crop);
        if (old != null && score(old) >= score(stats)) return false;
        best.put(crop, stats.clone());
        return true;
    }

    static int score(int[] s) {
        return CropsNhPlanner.statScore(s[0], s[1], s[2], MAX_GROWTH, 31, 31);
    }

    public static List<String> missing(String target, Set<String> owned, List<CropMutationEdge> edges,
                                      List<CropsNhPlanner.MutationPoolDef> pools) {
        Set<String> have = new HashSet<>();
        for (String id : owned) have.add(CropsNhPlanner.normalizeId(id));
        List<String> best = null;
        for (CropMutationEdge e : edges) {
            if (!CropsNhPlanner.cropIdMatches(e.outputCrop, target)) continue;
            List<String> absent = new ArrayList<>();
            for (String id : e.parents) if (!have.contains(CropsNhPlanner.normalizeId(id))) absent.add(id);
            if (best == null || absent.size() < best.size()) best = absent;
        }
        String hint = best != null && !best.isEmpty() ? "缺亲本 " + String.join(" + ", best) : "";
        for (CropsNhPlanner.MutationPoolDef pool : pools) {
            if (pool.members.stream().noneMatch(id -> CropsNhPlanner.cropIdMatches(id, target))) continue;
            List<String> examples = new ArrayList<>();
            int count = 0;
            for (String id : pool.members) {
                if (CropsNhPlanner.cropIdMatches(id, target)) continue;
                if (have.contains(CropsNhPlanner.normalizeId(id))) count++;
                else if (examples.size() < 4) examples.add(id);
            }
            if (count == 0 && !examples.isEmpty()) return Collections.singletonList(
                    (hint.isEmpty() ? "" : hint + "，或") + "用同种两株尝试概率突变，可选 " + String.join(" / ", examples));
        }
        if (!hint.isEmpty()) return Collections.singletonList(hint);
        return Collections.singletonList("请检查可用亲本组合、土壤或机器专属限制");
    }
}
