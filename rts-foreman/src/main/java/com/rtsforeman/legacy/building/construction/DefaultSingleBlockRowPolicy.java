package com.rtsforeman.legacy.building.construction;

/**
 * 没有特殊布局设定的单方块设备（工作台、炼药锅，以及以后新增的其它单方块）的默认排式策略
 * （2026-12-24 用户定）：<b>只在第一层（贴地，floorY + 1），一排八个，相邻无间隔</b>，不要供能设备 / 线缆。
 *
 * <p>{@link RowLayoutPolicies#forDevice} 会先让 {@code gt.singleblock}（GT 单方块、第二层）以及
 * 熔炉 / 箱子这些专门策略匹配；都匹配不上且 {@code !multiblock} 才落到这里。</p>
 */
final class DefaultSingleBlockRowPolicy extends StackedRowPolicy {
    static final String ID = "vanilla.singleblock.default";

    DefaultSingleBlockRowPolicy() {
        super(1, 1, 8, 0, 3);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean matches(BuildDevice device) {
        return device != null && !device.multiblock;
    }
}
