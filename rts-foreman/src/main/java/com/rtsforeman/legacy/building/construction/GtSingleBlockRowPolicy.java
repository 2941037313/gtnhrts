package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Collection;

/**
 * GT 单方块机器 的排式布局策略（默认）：
 * 每排 ≤ 8 台（rowMax 设置项默认 8）、相邻无间隔、抬到第二格、背面线格、最左供能机、排距 3。
 * 其它设备族（熔炉/工作台/炼药锅/其它 mod）不要套这个策略，要各自实现 {@link RowLayoutPolicy}。
 */
public final class GtSingleBlockRowPolicy implements RowLayoutPolicy {
    public static final String ID = "gt.singleblock";
    /** 默认每排台数（设置项可改）。 */
    public static final int DEFAULT_ROW_MAX = 8;

    private final int rowMax;

    public GtSingleBlockRowPolicy() {
        this(DEFAULT_ROW_MAX);
    }

    public GtSingleBlockRowPolicy(int rowMax) {
        this.rowMax = Math.max(1, rowMax);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean matches(BuildDevice device) {
        return device != null && !device.multiblock && "GT_SINGLEBLOCK".equals(device.stationKind);
    }

    public int rowMax() {
        return rowMax;
    }

    @Override
    public RowLayoutPlanner.Plan plan(AreaBox box, int machineY, BuildDevice device, int count,
                                      ForgeDirection facing, BuildWorldView view,
                                      Collection<BlockPos3> obstacles) {
        return RowLayoutPlanner.plan(box, machineY, device, count, facing, view, obstacles, rowMax);
    }

    @Override
    public RowLayoutPlanner.Plan planFrom(AreaBox box, int machineY, BuildDevice device, int count,
                                          ForgeDirection facing, BuildWorldView view,
                                          Collection<BlockPos3> obstacles, int startRow) {
        return RowLayoutPlanner.planFrom(box, machineY, device, count, facing, view, obstacles, rowMax, startRow);
    }
}
