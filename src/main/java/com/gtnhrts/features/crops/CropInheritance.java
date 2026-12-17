package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge;
import com.gtnhrts.features.crops.CropsNhPlanner.MutationPoolDef;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import java.util.*;
import java.util.function.Predicate;

import static com.gtnhrts.features.crops.CropsNhPlanner.*;

/** CropsNH 分别将参与亲本三项属性取整平均，再随机变动。这里只估算，收种后仍以实物为准。 */
final class CropInheritance {
    private final CropBreeding.StatGoal goal;
    private final Map<String,int[]> best = new LinkedHashMap<>();
    private final Map<String,Integer> counts = new HashMap<>();

    CropInheritance(CropBreeding.StatGoal goal) { this.goal = goal; }

    static CropInheritance from(CropSurvey survey, CropBreeding.StatGoal goal) {
        var stock = new CropInheritance(goal);
        for (var e : survey.stock().entrySet()) {
            if (e.getValue() <= 0 || !e.getKey().registryId.contains("#seed=")) continue;
            var bag = ItemKeyAdapter.toStack(e.getKey());
            stock.add(CropsNhRegistryBridge.identifySeedCropId(bag),CropsNhRegistryBridge.readSeedStatsFromStack(bag),e.getValue());
        }
        survey.seeds().forEach((id,n) -> {
            int other = n - stock.counts.getOrDefault(normalizeId(id),0);
            if (other > 0) stock.add(id,new int[]{1,1,1},other);
        });
        for (var field : survey.fields()) for (var p : field.plots())
            if (p.usablePlant() && !p.sick) stock.add(p.cropId,new int[]{p.growth,p.gain,p.resistance},1);
        return stock;
    }

    void add(String id, int[] stats, int amount) {
        if (id == null || id.isEmpty() || amount <= 0) return;
        String key = normalizeId(id);
        counts.merge(key,amount,Integer::sum);
        best.merge(key,stats,(a,b) -> goal.score(a) >= goal.score(b) ? a : b);
    }

    int[] predict(List<String> parents) {
        if (parents.size() < 2 || parents.size() > 4) return null;
        int[] sum = new int[3];
        for (String id : parents) {
            int[] stats = best.get(normalizeId(id));
            if (stats == null) return null;
            for (int i=0;i<3;i++) sum[i] += stats[i];
        }
        for (int i=0;i<3;i++) sum[i] /= parents.size();
        return sum;
    }

    int merit(List<String> parents) {
        int[] stats = predict(parents);
        if (stats == null) return Integer.MIN_VALUE;
        // 按离目标还有多远比较，避免单纯追求高 Gr 导致低 Gr 订单用错亲本。
        return -(4*Math.abs(goal.growth()-stats[0]) + 5*Math.max(0,goal.gain()-stats[1])
                + 6*Math.max(0,stats[2]-goal.resistance()));
    }

    CropMutationEdge prefer(String target, List<CropMutationEdge> fixed, List<MutationPoolDef> pools,
                            Predicate<String> fits, CropRoute normal) {
        int[] own = best.get(normalizeId(target));
        if (own != null && goal.accepts(own[0],own[1],own[2])) return null;
        // 与现有原种或原计划相比，至少节省约两次单项升级才重新杂交。突变池额外计入随机等待。
        int baseline = own == null ? Integer.MIN_VALUE : merit(List.of(target,target));
        if (own == null && !normal.steps().isEmpty()) baseline = merit(normal.steps().get(normal.steps().size()-1).parents);
        int score = Math.max(baseline,-4*goal.growth()-5*goal.gain()+9) + 8;
        CropMutationEdge choice = null;
        for (var edge : fixed) {
            if (!cropIdMatches(target,edge.outputCrop) || edge.parents.stream().anyMatch(p -> cropIdMatches(p,target))
                    || edge.parents.stream().map(CropsNhPlanner::normalizeId).distinct().count() != edge.parents.size()) continue;
            int rank = merit(edge.parents);
            if (rank > score && edge.parents.stream().allMatch(fits)) {
                choice = edge;
                score = rank;
            }
        }
        Set<String> conflicts = new HashSet<>();
        for (var edge : fixed) {
            if (!edge.poolMutation && edge.parents.size() == 2)
                conflicts.add(pairKey(edge.parents.get(0),edge.parents.get(1)));
        }
        for (var pool : pools) {
            if (pool.members.stream().noneMatch(id -> cropIdMatches(id,target))) continue;
            var known = pool.members.stream().filter(p -> !cropIdMatches(p,target) && best.containsKey(normalizeId(p)))
                    .filter(fits).toList();
            for (int i=0;i<known.size();i++) for (int j=i;j<known.size();j++) {
                String a = known.get(i), b = known.get(j);
                if (conflicts.contains(pairKey(a,b))) continue;
                var pair = List.of(a,b);
                int rank = merit(pair) - Math.min(32,4+pool.members.size());
                if (i==j && counts.get(normalizeId(a))<2) rank -= 8;
                if (rank <= score) continue;
                score = rank;
                choice = new CropMutationEdge(target,pair,true,pool.poolName,List.of(),null);
            }
        }
        return choice;
    }
}
