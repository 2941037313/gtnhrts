package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/** One allocation per physical stack, shared across concurrent drains. */
final class DrainCargo {
    record Fit(int mb, long score) {}
    interface Probe { Fit fill(ItemKey liquid, int need); }
    private record Stack(int slot, int size, int available, Probe probe) {}
    private final List<Stack> stacks = new ArrayList<>();
    private final Map<Integer, Integer> reserved = new LinkedHashMap<>();

    void add(int slot, int size, int available, Probe probe) {
        if (available > 0) stacks.add(new Stack(slot, size, available, probe));
    }

    Map<Integer, Integer> reserved() { return Map.copyOf(reserved); }

    void reserve(int slot, int count) {
        reserved.merge(slot, count, Integer::sum);
    }

    // One GUI transfer needs at most one split slot. Recheck subsequent waves after receipt.
    int allocate(Map<ItemKey, Integer> demand) {
        return allocate(demand, slot -> true);
    }

    int allocate(Map<ItemKey, Integer> demand, IntPredicate eligible) {
        if (demand.isEmpty()) return -1;
        boolean covered = true;
        int extra = 0;
        for (var entry : demand.entrySet()) {
            int need = entry.getValue();
            while (need > 0) {
                Stack best = null;
                Fit fit = null;
                for (var stack : stacks) {
                    if (reserved.getOrDefault(stack.slot, 0) >= stack.available || !eligible.test(stack.slot)) continue;
                    Fit candidate = stack.probe.fill(entry.getKey(), need);
                    if (candidate == null || candidate.mb <= 0) continue;
                    if (fit == null || candidate.score > fit.score
                            || candidate.score == fit.score && stack.size < best.size) {
                        best = stack;
                        fit = candidate;
                    }
                }
                if (best == null) {
                    covered = false;
                    break;
                }
                // Probe any remainder separately: fixed fills may reject less than a full bucket.
                int take = Math.min(best.available - reserved.getOrDefault(best.slot, 0), Math.max(1, need / fit.mb));
                reserved.merge(best.slot, take, Integer::sum);
                if (best.size > 1) extra = 1;
                need = (int) Math.max(0, need - (long) take * fit.mb);
            }
        }
        return covered ? extra : -1;
    }

    static boolean canCollect(int freeSlots, int extra) {
        return extra >= 0 && freeSlots >= extra;
    }
}
