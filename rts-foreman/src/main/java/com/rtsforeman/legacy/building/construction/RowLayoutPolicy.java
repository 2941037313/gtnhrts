package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Collection;

/**
 * 排式布局策略：一类设备一套规则。
 *
 * <p>「每排 8 台、相邻无间隔、抬到第二格、背面线、排距 3」只是 <b>GT 单方块机器</b> 的默认策略，
 * 不是所有设备的通用规则。熔炉、工作台、炼药锅、其他 mod 的机器需要各自写一个策略实现并登记到
 * {@link RowLayoutPolicies}（显式登记，不用反射）。</p>
 *
 * <p>策略可以控制的不只是数字（rowMax/间距），还能完全自定义 {@link #plan} 的几何。</p>
 */
public interface RowLayoutPolicy {
    /** 唯一 id，例如 {@code gt.singleblock}。设置里保存的就是这个 id。 */
    String id();

    /** 认领哪些设备（machineId / stationKind / 具体 device.id 都可以）。 */
    boolean matches(BuildDevice device);

    /** 给这台设备排 {@code count} 台。规则由策略自己定。 */
    RowLayoutPlanner.Plan plan(AreaBox box, int machineY, BuildDevice device, int count,
                               ForgeDirection facing, BuildWorldView view,
                               Collection<BlockPos3> obstacles);

    /**
     * 找空排：从第 {@code startRow} 排（0-based）开始算同一个规则。
     * 默认忽略排号（等价于从 0 开始）；线型逐排推进的策略要覆盖它。
     */
    default RowLayoutPlanner.Plan planFrom(AreaBox box, int machineY, BuildDevice device, int count,
                                           ForgeDirection facing, BuildWorldView view,
                                           Collection<BlockPos3> obstacles, int startRow) {
        return plan(box, machineY, device, count, facing, view, obstacles);
    }

    // ------------------------------------------------------------------
    //  可选几何钩子（默认值 = 现有 gt.singleblock 的行为；其它策略按需覆盖）
    // ------------------------------------------------------------------

    /**
     * 整平地面 floorY 之上，这一族机器的基准层 y。
     * 默认沿用 GT 单方块：floorY + 2（地面以上第二格，下面一层留空给漏斗）。
     * 普通单方块的第一层 = floorY + 1。
     */
    default int machineYFromFloor(int floorY) {
        return floorY + 2;
    }

    /** 一整排的满容量（新排按整排容量登记用）。默认沿用 gt.singleblock 的 rowCapacity。 */
    default int fullRowCount(AreaBox box, ForgeDirection facing, BuildDevice device) {
        return RowLayoutPlanner.rowCapacity(box, facing, RowLayoutPlanner.DEFAULT_ROW_MAX);
    }

    /** 从第 0 排起几何上最多还能试到第几排（0-based，「找空排」上界）。默认沿用排距 5 的旧公式。 */
    default int maxStartRow(AreaBox box, ForgeDirection facing) {
        return RowLayoutPlanner.maxStartRow(box, facing);
    }

    /**
     * 「待建」时这个槽位是否还可用。默认 = {@link RowLayoutPlanner#usableCellPending} 旧规则
     * （下面一层必须是空气）。多层堆叠 / 第一层贴地的策略覆盖它。
     *
     * @param belowIsScaffold 正下方是排式临时支撑块（待撤）时也允许（仅 GT 单方块的旧特例）
     */
    default boolean pendingCellUsable(AreaBox box, BuildWorldView view, BlockPos3 p, boolean belowIsScaffold) {
        return RowLayoutPlanner.usableCellPending(box, p.y, view, p, belowIsScaffold);
    }

    /** 这一族是否走「每排一台供能设备 + 每台机器背面一格线缆」的 GT 排式流程。默认 true；熔炉 / 箱子 / 普通单方块不要。 */
    default boolean usesRowSupply() {
        return true;
    }
}
