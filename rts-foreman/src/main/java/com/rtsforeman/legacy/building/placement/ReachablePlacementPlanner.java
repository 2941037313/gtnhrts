package com.rtsforeman.legacy.building.placement;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * 「当前可达的最近方块」——把建设选下一个目标的规则从欧氏 distSq 改成<b>真实步行代价</b>。
 *
 * <p>候选由调用方先过滤成「当前可安装」（有支撑 / 有相邻待放投影 等现有规则）。
 * 对每个候选调 {@link BuildNavPort#reachableStand}，不可达的跳过；
 * 在可达的里面按 {@code walkCost → hintOrder（规划顺序）→ reachCost → 坐标} 选最小。</p>
 *
 * <p>纯 Java，无 Minecraft 依赖，可直接无头测试。</p>
 */
public final class ReachablePlacementPlanner {
    private ReachablePlacementPlanner() {}

    public static final class Decision {
        public final PlacementTarget target;
        public final StandChoice choice;
        /** target 为 null 时的原因：NO_CANDIDATE / UNREACHABLE。 */
        public final String blockedReason;

        Decision(PlacementTarget target, StandChoice choice, String blockedReason) {
            this.target = target;
            this.choice = choice;
            this.blockedReason = blockedReason == null ? "" : blockedReason;
        }

        public boolean found() {
            return target != null && choice != null;
        }
    }

    /**
     * 从 {@code from} 出发，在候选里选「可达的最近」。
     * 全都不可达 / 候选为空 → {@link Decision#found()} 为 false，{@code blockedReason} 给出原因。
     */
    public static Decision next(BuildNavPort port, BlockPos3 from, Collection<PlacementTarget> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new Decision(null, null, "NO_CANDIDATE");
        }
        if (port == null || from == null) {
            return new Decision(null, null, "UNREACHABLE");
        }
        Decision best = null;
        boolean anyPortError = false;
        for (PlacementTarget t : candidates) {
            if (t == null) continue;
            try {
                StandChoice c = port.reachableStand(from, t);
                if (c == null) continue;
                Decision d = new Decision(t, c, "");
                if (best == null || BETTER.compare(d, best) < 0) best = d;
            } catch (Throwable error) {
                anyPortError = true;
            }
        }
        if (best != null) return best;
        return new Decision(null, null, anyPortError ? "UNREACHABLE" : "UNREACHABLE");
    }

    /** 所有可达候选，按同样的规则排好序（路线/批量用）。不可达的不出现。 */
    public static List<Decision> orderAll(BuildNavPort port, BlockPos3 from, Collection<PlacementTarget> candidates) {
        List<Decision> out = new ArrayList<>();
        if (port == null || from == null || candidates == null) return out;
        for (PlacementTarget t : candidates) {
            if (t == null) continue;
            try {
                StandChoice c = port.reachableStand(from, t);
                if (c != null) out.add(new Decision(t, c, ""));
            } catch (Throwable ignored) {
            }
        }
        out.sort(BETTER);
        return out;
    }

    /**
     * 路线（最近邻）：选当前可达最近 → 站到它的站位 → 从新位置再选最近 → …（重复直到没有可达的）。
     * 返回 visit 顺序的 Decision 列表；用来一次把整批 pending 排出顺序，避免来回折返。
     */
    public static List<Decision> route(BuildNavPort port, BlockPos3 from, Collection<PlacementTarget> candidates) {
        List<Decision> out = new ArrayList<>();
        if (port == null || from == null || candidates == null) return out;
        List<PlacementTarget> rest = new ArrayList<>();
        for (PlacementTarget t : candidates) if (t != null) rest.add(t);
        BlockPos3 cur = from;
        while (!rest.isEmpty()) {
            Decision d = next(port, cur, rest);
            if (!d.found()) break;
            out.add(d);
            rest.remove(d.target);
            cur = d.choice.stand;
        }
        return out;
    }

    private static final Comparator<Decision> BETTER = (a, b) -> {
        int r = Integer.compare(a.choice.walkCost, b.choice.walkCost);
        if (r != 0) return r;
        r = Integer.compare(a.target.hintOrder, b.target.hintOrder);
        if (r != 0) return r;
        r = Integer.compare(a.choice.reachCost, b.choice.reachCost);
        if (r != 0) return r;
        BlockPos3 pa = a.target.pos;
        BlockPos3 pb = b.target.pos;
        if (pa != null && pb != null) {
            r = Integer.compare(pa.x, pb.x);
            if (r != 0) return r;
            r = Integer.compare(pa.z, pb.z);
            if (r != 0) return r;
            r = Integer.compare(pa.y, pb.y);
            if (r != 0) return r;
        }
        return 0;
    };
}
