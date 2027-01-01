package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 只影响本单下一趟选路，不覆盖仓库库存。相同读数重复刷新不能让角色来回开同一个箱子。 */
public final class SupplyVisits {
    record Source(ItemKey key, BlockPos3 pos) {}
    private record Attempt(long time, int count, int stage, boolean empty) {}
    private final Map<Source, Attempt> attempts = new LinkedHashMap<>();
    private record Revisit(int stage, boolean changed) {}
    private final Map<Source, Revisit> retried = new LinkedHashMap<>();

    void remember(Source source, long time, int count, int stage, boolean empty) {
        attempts.put(source, new Attempt(time, count, stage, empty));
        if (empty) retried.remove(source);
    }

    public void remember(ItemKey key, BlockPos3 pos, int stage, boolean empty) {
        var registry = StationRegistry.get();
        remember(new Source(key, pos), registry.storageEvidence(pos).observedMs(),
                empty ? 0 : registry.getStoredCountIn(pos, key), stage, empty);
    }

    boolean retry(Source source, long time, int count) {
        var prior = attempts.get(source);
        if (prior == null || time <= prior.time || count <= 0) return false;
        if (!prior.empty) {
            // 同一工序可随刷新重试一次，数量确实变化可再试。持续补货不能让打不开的箱子反复抢占路线。
            var previous = retried.get(source);
            boolean changed = count != prior.count;
            if (previous != null && previous.stage == prior.stage && (previous.changed || !changed)) return false;
            retried.put(source, new Revisit(prior.stage, changed));
        }
        attempts.remove(source);
        return true;
    }

    public boolean refreshed(ItemKey key, BlockPos3 pos) {
        var source = new Source(key, pos);
        if (!attempts.containsKey(source)) return false;
        var registry = StationRegistry.get();
        var live = registry.storageEvidence(pos);
        return live.confidence() == StationRegistry.Confidence.CONFIRMED
                && retry(source, live.observedMs(), registry.getStoredCountIn(pos, key));
    }

    Map<ItemKey, Set<BlockPos3>> exclusions(Map<ItemKey, Set<BlockPos3>> empty,
            Set<BlockPos3> visited, Map<Integer, Map<BlockPos3, String>> reasons) {
        if (attempts.isEmpty()) return empty;
        var result = new LinkedHashMap<ItemKey, Set<BlockPos3>>();
        for (var source : java.util.List.copyOf(attempts.keySet())) {
            var prior = attempts.get(source);
            if (refreshed(source.key, source.pos)) {
                var set = empty.get(source.key);
                if (set != null && set.remove(source.pos) && set.isEmpty()) empty.remove(source.key);
                visited.remove(source.pos);
                var skips = reasons.get(prior.stage);
                if (skips != null) skips.remove(source.pos);
            } else if (!prior.empty) {
                result.computeIfAbsent(source.key, k -> new LinkedHashSet<>()).add(source.pos);
            }
        }
        empty.forEach((key, set) -> result.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(set));
        return result;
    }

    void inspected(Set<BlockPos3> positions) {
        attempts.entrySet().removeIf(e -> e.getValue().empty && positions.contains(e.getKey().pos));
    }

    void deposited(BlockPos3 pos) {
        attempts.keySet().removeIf(source -> source.pos.equals(pos));
        retried.keySet().removeIf(source -> source.pos.equals(pos));
    }

    void clear() {
        attempts.clear();
        retried.clear();
    }
}
