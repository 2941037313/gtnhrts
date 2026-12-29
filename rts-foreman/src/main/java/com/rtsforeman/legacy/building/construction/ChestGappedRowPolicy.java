package com.rtsforeman.legacy.building.construction;

/**
 * 箱子（{@code minecraft:chest}，设备 id {@code chest}）的排式策略（2026-12-24 用户定）：
 * <b>一排三层，每层六个，两个一组：xx空xx空xx</b>（每层 = 3 对双箱，对与对之间空 1 格。
 * 6 个箱子占 8 格：偏移 0,1,3,4,6,7）。
 *
 * <p>1.7.10 不允许三个箱子连在一起（两个相邻会自动并成一个双箱 = 一对，合法），
 * 所以是「两个一对、对间空一格」：xx空xx空xx。不是每两个之间都空（以前理解错成 0,2,4,6,8,10）。
 * 三层 y 连续（各层同一组 x/z，竖直叠放不会合并）。
 * 排与排沿朝向方向隔 3 格（避免相邻两排的箱子贴在一起）。不要供能设备 / 线缆。</p>
 */
final class ChestGappedRowPolicy extends StackedRowPolicy {
    // 2026-12-24 11:14 几何从「每格都空」(0,2,4,6,8,10) 改成「两个一对、对间空」(0,1,3,4,6,7) →
    // id 跟着换（pair），旧几何登记的排（...gap）不再匹配、不会被复用。
    static final String ID = "vanilla.chest.stack3x6pair";

    ChestGappedRowPolicy() {
        // 从第一层（floorY+1，贴地）开始叠 3 层：底层直接坐在整平地面上，不靠临时的脚手架。
        super(1, 3, 6, 0, 3);
    }

    /**
     * xx空xx空xx：每 2 个箱子一组、组与组之间 1 格空。
     * 6 个箱子偏移 = 0,1,3,4,6,7（占 8 格）。
     */
    @Override
    protected int layerOffset(int idx) {
        return (idx / 2) * 3 + (idx % 2);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean matches(BuildDevice device) {
        return device != null && !device.multiblock && ("chest".equals(device.id) || "minecraft:chest".equals(device.itemKey.registryId));
    }
}
