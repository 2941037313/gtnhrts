package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 多层堆叠式排式策略的公共实现（2026-12-24 用户定）。
 *
 * <pre>
 *   每「排」占一个水平带（沿朝向轴 1 格深），内部最多 {@code layers} 层（y 连续）。
 *   每一层沿排方向放 {@code perLayerMax} 台：相邻两台之间隔 {@code gap} 个空格。
 *   放满顺序：第 0 层从左到右 → 第 1 层 → … → 下一排。
 *   排与排之间沿朝向方向隔 {@code pitch - 1} 格（pitch 默认 3）。
 *   不要供能设备 / 线缆（原版熔炉、箱子、工作台、炼药锅都不用这套 GT 供电线）。
 * </pre>
 *
 * 子类只需要给出几何参数和匹配哪些设备（{@link #matches}）。
 * 与 {@link GtSingleBlockRowPolicy} 不同：没有「最左供能机列」，所有列都可以放机器。
 */
abstract class StackedRowPolicy implements RowLayoutPolicy {
    /** y 相对整平地面的偏移：2 = 地面以上第二格（GT 习惯）；1 = 第一层贴地。 */
    private final int baseOffset;
    private final int layers;
    private final int perLayerMax;
    private final int gap;
    private final int pitch;

    StackedRowPolicy(int baseOffset, int layers, int perLayerMax, int gap, int pitch) {
        this.baseOffset = baseOffset;
        this.layers = Math.max(1, layers);
        this.perLayerMax = Math.max(1, perLayerMax);
        this.gap = Math.max(0, gap);
        this.pitch = Math.max(1, pitch);
    }

    @Override
    public int machineYFromFloor(int floorY) {
        return floorY + baseOffset;
    }

    @Override
    public boolean usesRowSupply() {
        return false;
    }

    @Override
    public boolean pendingCellUsable(AreaBox box, BuildWorldView view, BlockPos3 p, boolean belowIsScaffold) {
        // 不要求下面必须是空气：第一层可能贴着地面；三层堆叠时上层的下面是下一层的机器。
        return RowLayoutPlanner.usableCellPending(box, p.y, view, p, true);
    }

    /**
     * 这一层里第 idx 台（0-based）沿排方向的偏移（格）。
     * 默认：均匀间隔（相邻之间隔 gap 格，GT 风格）。箱子覆盖成「每 2 个一组、组间 1 格空」= xx空xx空xx。
     */
    protected int layerOffset(int idx) {
        return idx * (1 + gap);
    }

    /** 工作区沿排方向的可用宽度 → 这一层最多放几台（按 layerOffset 的几何放得下几台）。 */
    private int perLayerFit(int width) {
        if (width < 1) return 0;
        int n = perLayerMax;
        while (n > 0 && layerOffset(n - 1) >= width) n--;
        return n;
    }

    private static boolean alongX(ForgeDirection f) {
        return f == ForgeDirection.SOUTH || f == ForgeDirection.NORTH;
    }

    @Override
    public int fullRowCount(AreaBox box, ForgeDirection facing, BuildDevice device) {
        if (box == null || facing == null) return 0;
        if (!alongX(facing) && facing != ForgeDirection.EAST && facing != ForgeDirection.WEST) return 0;
        int width = alongX(facing) ? (box.maxX - box.minX + 1) : (box.maxZ - box.minZ + 1);
        int per = perLayerFit(width);
        return per <= 0 ? 0 : per * layers;
    }

    @Override
    public int maxStartRow(AreaBox box, ForgeDirection facing) {
        if (box == null || facing == null) return 0;
        boolean ax = alongX(facing);
        if (!ax && facing != ForgeDirection.EAST && facing != ForgeDirection.WEST) return 0;
        int depth = ax ? (box.maxZ - box.minZ + 1) : (box.maxX - box.minX + 1);
        return Math.max(0, (depth - 1) / pitch);
    }

    @Override
    public RowLayoutPlanner.Plan plan(AreaBox box, int machineY, BuildDevice device, int count,
                                      ForgeDirection facing, BuildWorldView view,
                                      Collection<BlockPos3> obstacles) {
        return planFrom(box, machineY, device, count, facing, view, obstacles, 0);
    }

    @Override
    public RowLayoutPlanner.Plan planFrom(AreaBox box, int machineY, BuildDevice device, int count,
                                          ForgeDirection facing, BuildWorldView view,
                                          Collection<BlockPos3> obstacles, int startRow) {
        ForgeDirection f = facing == null ? ForgeDirection.SOUTH : facing;
        boolean ax = alongX(f);
        if (!ax && f != ForgeDirection.EAST && f != ForgeDirection.WEST) {
            return fail(RtsI18n.zhEn("机器朝向必须是 NORTH / SOUTH / EAST / WEST",
                    "facing must be NORTH / SOUTH / EAST / WEST"), f, machineY, perLayerMax);
        }
        if (box == null || device == null || view == null) {
            return fail(RtsI18n.zhEn("缺少参数", "Missing parameters"), f, machineY, perLayerMax);
        }
        int step = (f == ForgeDirection.SOUTH || f == ForgeDirection.EAST) ? 1 : -1;
        boolean positive = step > 0;
        int origin = ax ? (f == ForgeDirection.SOUTH ? box.minZ : box.maxZ)
                : (f == ForgeDirection.EAST ? box.minX : box.maxX);
        int axisMin = ax ? box.minX : box.minZ;
        int axisMax = ax ? box.maxX : box.maxZ;
        int width = axisMax - axisMin + 1;
        int perLayer = perLayerFit(width);
        if (perLayer <= 0) {
            return fail(RtsI18n.zhEn("工作区太窄：沿排方向放不下一台（当前 " + width + " 格）",
                    "Work area too narrow along the row axis"), f, machineY, perLayerMax);
        }
        int hiY = machineY + layers - 1;
        if (machineY < box.minY || hiY > box.maxY) {
            return fail(RtsI18n.zhEn("工作区高度不够：这一族要 " + layers + " 层（y=" + machineY + ".." + hiY
                            + "），当前工作区 y=" + box.minY + ".." + box.maxY
                            + "；扩大工作区或改用更低的地面",
                    "Work area too short vertically"), f, machineY, perLayerMax);
        }
        int cap = perLayer * layers;
        int want = Math.max(1, count);
        int remaining = want;
        int r = Math.max(0, startRow);
        int dMin = ax ? box.minZ : box.minX;
        int dMax = ax ? box.maxZ : box.maxX;
        List<RowLayoutPlanner.Row> rows = new ArrayList<>();
        while (remaining > 0) {
            int rowCoord = origin + step * (r * pitch);
            if (rowCoord < dMin || rowCoord > dMax) {
                return fail(RtsI18n.zhEn("工作区沿朝向方向放不下第 " + (r + 1) + " 排（排距 " + pitch
                                + "，需要 " + (r * pitch + 1) + " 格深，当前 " + (dMax - dMin + 1)
                                + " 格）；扩大工作区或减少数量",
                        "Work area too shallow along the facing axis for row " + (r + 1)), f, machineY, perLayerMax);
            }
            int take = Math.min(cap, remaining);
            List<BlockPos3> machines = new ArrayList<>(take);
            for (int k = 0; k < take; k++) {
                int layer = k / perLayer;
                int idx = k % perLayer;
                int along = axisMin + layerOffset(idx);
                int y = machineY + layer;
                BlockPos3 p = ax ? new BlockPos3(along, y, rowCoord) : new BlockPos3(rowCoord, y, along);
                if (blocked(obstacles, p)) {
                    return fail(RtsI18n.zhEn("第 " + (r + 1) + " 排第 " + (k + 1) + " 格被占用 @" + p.x + "," + p.y + "," + p.z,
                            "Row cell occupied"), f, machineY, perLayerMax);
                }
                // 不要求「下面必须是空气」：第一层可能贴地（默认策略），上面几层的下面是下一层机器。
                if (!RowLayoutPlanner.usableCellPending(box, p.y, view, p, true)) {
                    return fail(RtsI18n.zhEn("第 " + (r + 1) + " 排第 " + (k + 1) + " 格不可放 @" + p.x + "," + p.y + "," + p.z
                                    + "（被占 / 未加载 / 受保护 / 玩家站在此）",
                            "Row cell not usable @" + p.x + "," + p.y + "," + p.z), f, machineY, perLayerMax);
                }
                machines.add(p);
            }
            rows.add(new RowLayoutPlanner.Row(r + 1, machines, null, Collections.<BlockPos3>emptyList()));
            remaining -= take;
            r++;
        }
        return new RowLayoutPlanner.Plan(rows, "", f, machineY, perLayer);
    }

    private static boolean blocked(Collection<BlockPos3> obstacles, BlockPos3 p) {
        if (obstacles == null) return false;
        for (BlockPos3 o : obstacles) if (o != null && o.equals(p)) return true;
        return false;
    }

    private static RowLayoutPlanner.Plan fail(String reason, ForgeDirection f, int machineY, int rowMax) {
        return new RowLayoutPlanner.Plan(null, reason, f, machineY, rowMax);
    }
}
