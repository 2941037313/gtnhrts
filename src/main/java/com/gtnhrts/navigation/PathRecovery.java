package com.gtnhrts.navigation;

import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 客户端线程按当前目标记录失败，把当次重算需要的方向代价单独交给后台搜索。 */
final class PathRecovery {
    private static final int MEMORY_TICKS = 240;
    private static final double EDGE_PENALTY = 40.0;
    private final List<BlockedStep> blocked = new ArrayList<>();
    private BlockPos3 lastFailurePosition;
    private int failures;
    private BlockPos3 searchOrigin;
    private int repeatedSearches;

    /** 飞行和地面识别来回切换也可能触发重算。仅在真正离开附近区域后重新计数。 */
    boolean repeatedSearch(BlockPos3 feet) {
        if (searchOrigin == null || searchOrigin.distSq(feet) >= 9) {
            searchOrigin = feet;
            repeatedSearches = 0;
        }
        return ++repeatedSearches > 6;
    }

    private record BlockedStep(long from, long to, double cost, long expires) {}

    void clear() {
        failures = 0;
        lastFailurePosition = null;
        blocked.clear();
        searchOrigin = null;
        repeatedSearches = 0;
    }

    void reachedWaypoint(BlockPos3 feet) {
        if (lastFailurePosition != null && feet.distSq(lastFailurePosition) >= 16) {
            failures = 0;
            lastFailurePosition = null;
        }
    }

    boolean exhaustedRetries(BlockPos3 feet) {
        lastFailurePosition = feet;
        return ++failures >= 3;
    }

    /** 同一格的顶梁会挡住正面和两个斜向入口。保持上下层代价不变，优先从下方或上方绕过。 */
    void rememberBlockedAirspace(BlockPos3 to, long tick) {
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x != 0 || z != 0) rememberBlockedStep(to.offset(x,0,z), to, tick);
        }
    }

    void rememberBlockedStep(BlockPos3 from, BlockPos3 to, long tick) {
        remember(from, to, tick, EDGE_PENALTY, false);
    }

    /** 同一条步行边第一次受阻仍允许走唯一通道。滑落后无法迈上的台阶和反复失败的边暂时禁用。 */
    void rememberFailedWalk(BlockPos3 feet, BlockPos3 from, BlockPos3 to, long tick) {
        boolean lostSupport = to.y > feet.y + 1 && to.y == from.y + 1;
        remember(from, to, tick, lostSupport ? Double.POSITIVE_INFINITY : EDGE_PENALTY, true);
        if (!feet.equals(from) && !feet.equals(to)) remember(feet, to, tick, EDGE_PENALTY, true);
    }

    private void remember(BlockPos3 from, BlockPos3 to, long tick, double cost, boolean forbidRepeat) {
        long source = AStarPathFinder.packNodeKey(from.x, from.y, from.z);
        long target = AStarPathFinder.packNodeKey(to.x, to.y, to.z);
        for (int i = blocked.size() - 1; i >= 0; i--) {
            BlockedStep edge = blocked.get(i);
            if (edge.expires <= tick) {
                blocked.remove(i);
            } else if (edge.from == source && edge.to == target) {
                cost = forbidRepeat ? Double.POSITIVE_INFINITY : cost + edge.cost;
                blocked.remove(i);
            }
        }
        blocked.add(new BlockedStep(source, target, cost, tick + MEMORY_TICKS));
    }

    Map<Long, Map<Long, Double>> snapshot(long tick) {
        blocked.removeIf(edge -> edge.expires <= tick);
        if (blocked.isEmpty()) return Collections.emptyMap();
        Map<Long, Map<Long, Double>> costs = new HashMap<>();
        for (BlockedStep edge : blocked) {
            costs.computeIfAbsent(edge.from, k -> new HashMap<>()).put(edge.to, edge.cost);
        }
        return costs;
    }
}
