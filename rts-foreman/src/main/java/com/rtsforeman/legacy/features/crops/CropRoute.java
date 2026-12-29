package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropMutationEdge;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner.MutationPoolDef;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner.PoolPairSelector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.rtsforeman.legacy.features.crops.CropsNhPlanner.normalizeId;

/**
 * 选定一条育种依赖链。完整的固定路线优先，缺亲本时再考虑突变池。
 * 诊断用的缺口始终与实际可先做的分支来自同一条路线。
 */
record CropRoute(List<CropMutationEdge> steps, Set<String> missing, boolean inherit) {
    CropRoute(List<CropMutationEdge> steps, Set<String> missing) {
        this(steps,missing,false);
    }

    CropRoute {
        steps = List.copyOf(steps);
        missing = Collections.unmodifiableSet(new LinkedHashSet<>(missing));
    }

    private static final CropRoute HAVE = new CropRoute(List.of(), Set.of());

    static CropRoute find(String goal, Set<String> owned, List<CropMutationEdge> fixed,
                          List<MutationPoolDef> pools, PoolPairSelector choose, Predicate<String> growable) {
        return find(goal,owned,fixed,pools,choose,growable,id -> false);
    }

    static CropRoute find(String goal, Set<String> owned, List<CropMutationEdge> fixed,
                          List<MutationPoolDef> pools, PoolPairSelector choose, Predicate<String> growable,
                          Predicate<String> hasAlternateSeed) {
        String target = normalizeId(goal);
        Map<String, CropRoute> roots = new LinkedHashMap<>();
        for (String crop : owned) roots.put(normalizeId(crop), HAVE);
        if (roots.containsKey(target)) return HAVE;

        // 只检查目标的祖先。大多数任务不需要遍历全部作物的土壤列表。
        Set<String> ancestors = new LinkedHashSet<>(Set.of(target));
        int previous;
        do {
            previous = ancestors.size();
            for (CropMutationEdge e : fixed) if (ancestors.contains(normalizeId(e.outputCrop))) {
                for (String p : e.parents) if (!roots.containsKey(normalizeId(p))) ancestors.add(normalizeId(p));
            }
        } while (ancestors.size() > previous);
        List<CropMutationEdge> related = fixed.stream().filter(e -> ancestors.contains(normalizeId(e.outputCrop))).toList();
        // 在已有种植条件下能完成的路线优先。所有路线均需补料时，交给逐田检查列出精确缺口。
        Map<String, Boolean> cache = new HashMap<>();
        Predicate<String> fits = id -> cache.computeIfAbsent(normalizeId(id), unused -> growable.test(id));
        Predicate<CropMutationEdge> usableEdge = e -> fits.test(e.outputCrop) && e.parents.stream().allMatch(fits);
        CropRoute direct = expandFixed(target, roots, related.stream().filter(usableEdge).toList());
        if (direct != null) return direct;
        List<CropMutationEdge> viable = fixed.stream().filter(usableEdge).toList();
        Set<String> usable = new LinkedHashSet<>();
        for (String id : owned) if (fits.test(id)) usable.add(id);
        List<MutationPoolDef> validPools = new ArrayList<>();
        for (MutationPoolDef pool : pools) {
            List<String> members = pool.members.stream().filter(fits).toList();
            if (members.size() > 1) validPools.add(new MutationPoolDef(pool.poolName, members));
        }
        // 缺料只影响这轮能否种植，不能抹掉游戏仍会先检查的固定配方。
        Set<String> conflicts = CropsNhPlanner.fixedPairs(fixed);
        PoolPairSelector safePair = (out,pool,known,ignored) -> {
            List<String> pair = choose == null ? null : choose.selectPair(out,pool,known,fixed);
            if (pair != null && pair.size() == 2 && known.containsAll(pair)
                    && !conflicts.contains(CropsNhPlanner.pairKey(pair.get(0),pair.get(1)))) return pair;
            return CropsNhPlanner.pickCollisionFreePair(known,conflicts);
        };
        List<CropMutationEdge> available = CropsNhPlanner.planMutationChain(usable,goal,viable,validPools,safePair);
        if (!available.isEmpty()) return new CropRoute(available, Set.of());

        direct = expandFixed(target, roots, fixed);
        if (direct != null) return direct;
        List<CropMutationEdge> all = CropsNhPlanner.planMutationChain(owned,goal,fixed,pools,safePair);
        if (!all.isEmpty()) return new CropRoute(all, Set.of());

        // 能直接用树苗、蔬菜等种下的作物可作为缺口，避免从环形配方倒推出目标自身。
        Set<String> produced = new LinkedHashSet<>();
        for (CropMutationEdge edge : fixed) produced.add(normalizeId(edge.outputCrop));
        Map<String, CropRoute> partial = new LinkedHashMap<>(roots);
        for (CropMutationEdge edge : related) {
            for (String id : edge.parents) {
                String key = normalizeId(id);
                if (key.equals(target) || partial.containsKey(key)
                        || produced.contains(key) && !hasAlternateSeed.test(id)) continue;
                List<CropMutationEdge> viaPool = owned.isEmpty() ? List.of()
                        : CropsNhPlanner.planMutationChain(owned,id,fixed,pools,safePair);
                partial.put(key, viaPool.isEmpty() ? new CropRoute(List.of(), Set.of(id)) : new CropRoute(viaPool, Set.of()));
            }
        }
        CropRoute plan = expandFixed(target, partial, related);
        return plan == null ? new CropRoute(List.of(), Set.of(goal)) : plan;
    }

    /** 旧接口可直接指定末步亲本。先匹配固定配方，再确认这组亲本能进入目标突变池。 */
    static CropMutationEdge explicitRecipe(String goal, List<String> parents,
                                           List<CropMutationEdge> fixed, List<MutationPoolDef> pools) {
        if (parents.size() < 2 || parents.size() > 4) return null;
        List<String> want = parents.stream().map(CropsNhPlanner::normalizeId).sorted().toList();
        String target = normalizeId(goal);
        if (want.contains(target) || want.contains("")) return null;
        boolean conflict = false;
        for (CropMutationEdge edge : fixed) {
            if (!edge.parents.stream().map(CropsNhPlanner::normalizeId).sorted().toList().equals(want)) continue;
            if (normalizeId(edge.outputCrop).equals(target)) return edge;
            conflict = true;
        }
        if (conflict || parents.size() != 2) return null;
        for (MutationPoolDef pool : pools) {
            List<String> members = pool.members.stream().map(CropsNhPlanner::normalizeId).toList();
            if (members.contains(target) && members.containsAll(want))
                return new CropMutationEdge(goal,parents,true,pool.poolName,List.of(),null);
        }
        return null;
    }

    private static CropRoute expandFixed(String target, Map<String, CropRoute> roots, List<CropMutationEdge> fixed) {
        Map<String, CropRoute> paths = new LinkedHashMap<>(roots);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (CropMutationEdge edge : fixed) {
                String key = normalizeId(edge.outputCrop);
                if (roots.get(key) == HAVE || edge.parents.size() < 2 || edge.parents.size() > 4
                        || edge.parents.stream().map(CropsNhPlanner::normalizeId).distinct().count() != edge.parents.size()) continue;
                LinkedHashMap<String, CropMutationEdge> steps = new LinkedHashMap<>();
                Set<String> missing = new LinkedHashSet<>();
                boolean ready = true;
                for (String id : edge.parents) {
                    CropRoute parent = paths.get(normalizeId(id));
                    if (parent == null) { ready = false; break; }
                    for (CropMutationEdge step : parent.steps) steps.putIfAbsent(normalizeId(step.outputCrop), step);
                    missing.addAll(parent.missing);
                }
                if (!ready || steps.containsKey(key)
                        || missing.stream().anyMatch(id -> normalizeId(id).equals(key))) continue;
                steps.put(key, edge);
                CropRoute old = paths.get(key);
                if (old != null && (old.missing.size() < missing.size()
                        || old.missing.size() == missing.size() && old.steps.size() <= steps.size())) continue;
                paths.put(key, new CropRoute(new ArrayList<>(steps.values()), missing));
                changed = true;
            }
        }
        return paths.get(target);
    }
}
