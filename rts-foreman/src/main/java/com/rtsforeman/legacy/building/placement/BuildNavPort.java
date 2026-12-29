package com.rtsforeman.legacy.building.placement;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 建设逻辑 ↔ 路径规划的端口（适配器接口）。
 *
 * <p>「从我现在站的地方，到目标的可达站位是哪个、要走几步」——建设逻辑只调这个，
 * 不直接碰 A* / NavigationEngine。真机实现用真实寻路（RTS pathing 或本地 BFS 网格），
 * 测试实现传假代价表。</p>
 */
public interface BuildNavPort {
    /**
     * 从 {@code from} 出发，放 {@code target} 的可达站位；不可达（没路 / 没站位）返回 {@code null}。
     */
    StandChoice reachableStand(BlockPos3 from, PlacementTarget target);

    /**
     * 批量版本：一次搜索算出所有候选的可达站位（不可达的直接不出现在返回 map 里）。
     * 默认逐个调 {@link #reachableStand}；真实适配器可覆盖成一次多目标 flood。
     */
    default Map<PlacementTarget, StandChoice> reachableStands(BlockPos3 from, Collection<PlacementTarget> targets) {
        Map<PlacementTarget, StandChoice> out = new LinkedHashMap<>();
        if (targets == null) return out;
        for (PlacementTarget t : targets) {
            if (t == null) continue;
            StandChoice c = reachableStand(from, t);
            if (c != null) out.put(t, c);
        }
        return out;
    }

    /** 从 from 走到 stand 的步行代价（步数）；走不到返回 -1。 */
    int walkCost(BlockPos3 from, BlockPos3 stand);
}
