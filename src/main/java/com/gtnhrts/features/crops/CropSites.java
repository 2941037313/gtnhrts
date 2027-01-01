package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropDispatch.Job;
import com.gtnhrts.features.crops.CropSchedule.Step;
import com.gtnhrts.features.crops.CropSchedule.Work;
import com.gtnhrts.features.crops.CropsFarmBuilderPlanner.FarmLayout;
import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.world.BlockPos3;
import java.util.function.Function;

import java.util.*;

import static com.gtnhrts.features.crops.CropsNhPlanner.cropIdMatches;
import static com.gtnhrts.features.crops.CropsNhPlanner.normalizeId;

/** 先给每条已就绪的路线保留首位，再分配同配方的副本。各位独占亲本，水源可共用。 */
final class CropSites {
    private final Set<BlockPos3> soil = new HashSet<>();
    private final Set<BlockPos3> water = new HashSet<>();
    private final Set<BlockPos3> excludedCenters = new HashSet<>();

    boolean claim(FarmLayout area) {
        if (area == null) return true;
        for (BlockPos3 p : area.farmlandSoilPositions)
            if (soil.contains(p) || water.contains(p)) return false;
        for (BlockPos3 p : area.waterPits) if (soil.contains(p)) return false;
        for (BlockPos3 p : area.crossCropPositions) if (excludedCenters.contains(p)) return false;
        soil.addAll(area.farmlandSoilPositions);
        water.addAll(area.waterPits);
        // 中心至少相距三步，两个十字不能共享或干扰正交邻格。
        for (BlockPos3 p : area.crossCropPositions)
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++)
                if (Math.abs(dx) + Math.abs(dz) <= 2) excludedCenters.add(p.offset(dx,0,dz));
        return true;
    }

    static List<Job> expand(List<CropSchedule.Field> fields, List<Job> initial,
                            Function<Step,List<FarmLayout>> layouts) {
        CropSites sites = new CropSites();
        List<Job> result = new ArrayList<>();
        Map<String,Job> owner = new LinkedHashMap<>();
        List<Job> recipes = new ArrayList<>();
        for (Job job : initial) {
            if (!sites.claim(job.area())) continue;
            result.add(job);
            owner.put(job.step().field().zone().id,job);
            if (job.step().work() == Work.CROSS || job.step().work() == Work.LEVEL) recipes.add(job);
        }
        if (recipes.isEmpty()) return result;
        // 按田轮流补位，避免种子有限时第一块田先占完全部份额。
        List<Deque<Job>> groups = new ArrayList<>();
        int turn = 0;
        // 只有两组种子时，先让两块田各开一组，再向优先田追加。
        var ordered = new ArrayList<>(fields);
        ordered.sort(Comparator.comparing(field -> owner.containsKey(field.zone().id)));
        for (var field : ordered) {
            if (!field.loaded()) continue;
            var zone = field.zone();
            Job primary = owner.get(zone.id);
            if (primary != null && !recipes.contains(primary)) continue;
            // 两个亲本可以拐角排列。直接按实际占地和中心间距判断，不能把每组当成独占 3×3。
            Deque<Job> group = new ArrayDeque<>();
            for (int attempt = 0; attempt < recipes.size() && group.isEmpty(); attempt++) {
                var base = (primary != null ? primary : recipes.get((turn + attempt) % recipes.size())).step();
                Step copy = new Step(field,base.work(),base.target(),base.recipe(),base.quantity());
                for (var layout : layouts.apply(copy)) {
                    if (!sites.claim(layout)) continue;
                    group.add(new Job(copy,layout,true));
                }
                if (primary != null) break;
            }
            if (!group.isEmpty()) groups.add(group);
            if (primary == null) turn++;
        }
        while (!groups.isEmpty()) {
            for (var group : groups) result.add(group.removeFirst());
            groups.removeIf(Deque::isEmpty);
        }
        return result;
    }

    /** 按实际座位扣除已有亲本，同种自交的两个空位需要两份。 */
    static Map<String,Integer> missing(Job job, Map<BlockPos3,CropPlotState> plots) {
        Map<String,Integer> need = new LinkedHashMap<>();
        if (job.area() == null || job.area().crossCropPositions.isEmpty()) return need;
        var parents = job.step().parents();
        for (int i = 0; i < parents.size(); i++) {
            String parent = parents.get(i);
            var plant = plots.get(job.area().parentCropPositions.get(i));
            if (plant == null || !plant.usablePlant() || !cropIdMatches(plant.cropId,parent))
                need.merge(normalizeId(parent),1,Integer::sum);
        }
        return need;
    }

    static boolean canTend(CropPlotState p, String bulkTarget) {
        return p.weed || bulkTarget != null && p.mature && !p.sick && cropIdMatches(p.cropId,bulkTarget);
    }

    /** 先清草。多株可收时先照顾还没轮到的，同一轮就近收，刚操作过的留给服务器同步。 */
    static CropPlotState nextPlant(List<CropPlotState> candidates, BlockPos3 feet,
                                   Map<BlockPos3,Long> recent, long now) {
        CropPlotState best = null;
        long oldest = Long.MAX_VALUE;
        for (var p : candidates) {
            long last = recent.getOrDefault(p.pos,0L);
            if (last != 0 && now - last < (p.weed ? 1500 : 2000)) continue;
            if (best == null || p.weed && !best.weed || p.weed == best.weed
                    && (last < oldest || last == oldest && p.pos.distSq(feet) < best.pos.distSq(feet))) {
                best = p;
                oldest = last;
            }
        }
        return best;
    }

    static int priority(Job job, Map<BlockPos3,CropPlotState> plots) {
        FarmLayout area = job.area();
        if (area == null) return 1;
        boolean repair = false, mature = false, ready = true;
        for (var pos : area.parentCropPositions) {
            var p = plots.get(pos);
            if (p != null && p.weed) return 4;
            if (p == null || p.isEmpty()) repair = true;
            if (p == null || !p.readyParent()) ready = false;
            if (p != null && p.mature && cropIdMatches(p.cropId,job.step().target())) mature = true;
        }
        if (area.crossCropPositions.isEmpty()) return mature ? 3 : 1;
        var center = plots.get(area.crossCropPositions.get(0));
        if (center != null && center.weed) return 4;
        if (center != null && !center.isEmpty()) {
            if (center.mature && cropIdMatches(center.cropId,job.step().target())) return 3;
            if (!cropIdMatches(center.cropId,job.step().target())) return 2;
        }
        if (repair || (ready && (center == null || center.isEmpty() && !center.crossCrop))) return 2;
        return 0;
    }

    record Allocation(List<Job> start, Map<String,Integer> booked, Set<String> multiply) {}

    /** 主位优先。扩繁只填实际缺口，不能把未长成的种子计入本轮库存。 */
    static Allocation allocate(List<Job> active, List<Job> pending, Map<String,Integer> seeds,
                               Set<String> loaded, Map<BlockPos3,CropPlotState> plots) {
        Map<String,Integer> free = new LinkedHashMap<>();
        seeds.forEach((id,n) -> free.merge(normalizeId(id),n,Math::max));
        Map<String,Integer> booked = new LinkedHashMap<>();
        for (var site : active) {
            if (!loaded.contains(site.step().field().zone().id)) continue;
            missing(site,plots).forEach((id,n) -> {
                free.merge(id,-n,Integer::sum);
                booked.merge(id,n,Integer::sum);
            });
        }
        Set<String> multiply = new LinkedHashSet<>();
        free.forEach((k,v) -> { if (v < 0) multiply.add(k); });
        List<Job> start = new ArrayList<>();
        for (var site : pending) {
            if (!loaded.contains(site.step().field().zone().id)) continue;
            var need = missing(site,plots);
            if (!book(free,need)) {
                for (var e : need.entrySet())
                    if (free.getOrDefault(e.getKey(),0) < e.getValue()) multiply.add(e.getKey());
                continue;
            }
            need.forEach((id,n) -> booked.merge(id,n,Integer::sum));
            start.add(site);
        }
        return new Allocation(start,booked,multiply);
    }

    /** 整组够种才启动额外工位。失败时不扣任何一种种子。 */
    static boolean book(Map<String,Integer> free, Map<String,Integer> need) {
        for (var e : need.entrySet()) if (free.getOrDefault(e.getKey(),0) < e.getValue()) return false;
        need.forEach((crop,n) -> free.merge(crop,-n,Integer::sum));
        return true;
    }
}
