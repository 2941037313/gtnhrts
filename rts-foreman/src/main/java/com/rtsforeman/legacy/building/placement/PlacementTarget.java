package com.rtsforeman.legacy.building.placement;

import com.rtsforeman.legacy.world.BlockPos3;

/**
 * 建设要放的「一个目标」：方块坐标 + 种类标签 + 规划顺序 hint。
 *
 * <p>建设逻辑（BuildOrderManager / TaskManager 的投影调度）只产出这些目标；
 * 「下一步先放哪个、站哪里、怎么走」交给 {@link BuildNavPort} + {@link ReachablePlacementPlanner}。
 * 纯 Java，可直接无头测试。</p>
 */
public final class PlacementTarget {
    /** 目标方块坐标。 */
    public final BlockPos3 pos;
    /** 种类标签（MACHINE / SUPPLY / CABLE / SCAFFOLD / LIGHT …），只用于日志与诊断。 */
    public final String kind;
    /** 规划顺序（tie-break 用；不是硬顺序）。 */
    public final int hintOrder;

    public PlacementTarget(BlockPos3 pos, String kind, int hintOrder) {
        this.pos = pos;
        this.kind = kind == null ? "" : kind;
        this.hintOrder = hintOrder;
    }

    @Override
    public String toString() {
        return kind + "@" + pos + "#" + hintOrder;
    }
}
