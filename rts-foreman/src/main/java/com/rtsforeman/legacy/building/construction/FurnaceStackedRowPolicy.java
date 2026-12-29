package com.rtsforeman.legacy.building.construction;

/**
 * 熔炉（{@code minecraft:furnace}，设备 id {@code furnace}）的排式策略（2026-12-24 用户定）：
 * <b>一排三层，一层八个</b>。三层 y 连续叠放（floorY+1 → +2 → +3，从贴地第一层开始），
 * 同层相邻无间隔；不要供能设备 / 线缆。放在 floorY+1 让底层直接坐在整平地面上（不需要脚手架垫在下面），
 * 只有 GT 单方块（{@code gt.singleblock}）沿用「第二层、下面留空」。
 */
final class FurnaceStackedRowPolicy extends StackedRowPolicy {
    static final String ID = "vanilla.furnace.stack3x8";

    FurnaceStackedRowPolicy() {
        super(1, 3, 8, 0, 3);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean matches(BuildDevice device) {
        return device != null && !device.multiblock && "furnace".equals(device.id);
    }
}
