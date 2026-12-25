package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.DemolitionOrder;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Deterministic bounded expansion; execution is never performed for truncated candidates. */
public final class DemolitionChainPlanner {
    public interface NeighborSource { List<GridPos> neighbors(GridPos pos); }
    public record Plan(List<DemolitionTarget> executable, List<DemolitionTarget> truncated, int truncatedCount) {
        public Plan { executable = List.copyOf(executable); truncated = List.copyOf(truncated); }
        public boolean isTruncated() { return truncatedCount > 0; }
    }
    private DemolitionChainPlanner() { }
    public static Plan expand(DemolitionOrder order, Function<GridPos,BlockIdentity> world, NeighborSource neighbors,
            Predicate<GridPos> safetyPrefilter) {
        Objects.requireNonNull(order); Objects.requireNonNull(world); Objects.requireNonNull(neighbors); Objects.requireNonNull(safetyPrefilter);
        List<DemolitionTarget> exec = new ArrayList<>(), trunc = new ArrayList<>(); Set<GridPos> seen = new LinkedHashSet<>();
        ArrayDeque<GridPos> queue = new ArrayDeque<>();
        for (DemolitionTarget t : order.targets()) if (seen.add(t.pos())) queue.add(t.pos());
        List<DemolitionTarget> explicit = order.targets();
        Set<GridPos> explicitPos = new LinkedHashSet<>(); for (DemolitionTarget t : explicit) explicitPos.add(t.pos());
        int index = 0;
        while (!queue.isEmpty()) {
            GridPos pos = queue.removeFirst();
            DemolitionTarget target;
            if (index < explicit.size() && explicit.get(index).pos().equals(pos)) target = explicit.get(index); else target = null;
            BlockIdentity actual = world.apply(pos);
            if (target == null) {
                // Expansion requires an observed identity, readable safety prefilter and same identity as its seed.
                if (actual == null || !safetyPrefilter.test(pos)) continue;
                DemolitionTarget seed = nearestSeed(seen, pos, world, explicit); if (seed == null) continue;
                target = new DemolitionTarget(pos, actual, "chain");
            }
            if (!safetyPrefilter.test(pos)) { index++; continue; }
            if (exec.size() >= DemolitionOrder.MAX_CHAIN_REMOVE) { trunc.add(target); }
            else { exec.add(target); }
            // Continue deterministic traversal to enumerate remaining unsafe/truncated candidates, never execute them.
            for (GridPos n : neighbors.neighbors(pos)) if (n != null && seen.add(n)) queue.addLast(n);
            index++;
        }
        return new Plan(exec, trunc, trunc.size());
    }
    private static DemolitionTarget nearestSeed(Set<GridPos> seen, GridPos pos, Function<GridPos,BlockIdentity> world, List<DemolitionTarget> explicit) {
        BlockIdentity candidate = world.apply(pos); if (candidate == null) return null;
        for (DemolitionTarget t : explicit) if (t.expected().equals(candidate)) return t;
        return null;
    }
}
