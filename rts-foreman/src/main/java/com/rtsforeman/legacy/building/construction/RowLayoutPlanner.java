package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 排式布局规划器（v1）——按 2026-12-23 定下的规则给单方块机器排布：
 *
 * <pre>
 *  供 线 线 线 …           ← 管线排：最左一台供能设备，右边每条线对着下面一台机器
 *  空 设 设 设 …           ← 生产排：第 1 格（供能机正下方）空着，机器从第 2 格起、相邻无间隔
 *  空 空 空                ← 相邻两排之间至少 3 格
 *  供 线 线 …
 *  空 设 设 …
 * </pre>
 *
 * <ul>
 *   <li>一排最多 {@link #DEFAULT_ROW_MAX} 台机器（默认 8）。</li>
 *   <li>所有机器朝同一个方向（工作区 facing，{@code NORTH/SOUTH/EAST/WEST}）。</li>
 *   <li>机器在 {@code machineY}（整平地面以上的第二格），下面一层留空（以后塞漏斗）。</li>
 *   <li>{@code facing} 的朝向 = 机器正面；管线排在机器背面（{@code facing} 的反方向）。</li>
 *   <li>规划从区的一个角开始：贴着区边一排排往里铺。放不下 → 失败（整个计划不用）。</li>
 * </ul>
 *
 * <p>纯 Java（只读 {@link BuildWorldView}），可直接无头测试。</p>
 */
public final class RowLayoutPlanner {
    public static final int DEFAULT_ROW_MAX = 8;
    public static final int DEFAULT_ROW_GAP = 3;

    private RowLayoutPlanner() {}

    /** 一排：管线排（供能设备 + 线）+ 它对应的机器排。 */
    public static final class Row {
        /** 1-based 行号（按摆放顺序）。 */
        public final int index;
        /** 这一排的机器（相邻、无间隔、≤ rowMax）。 */
        public final List<BlockPos3> machines;
        /** 管线排最左的供能设备位置（一台）；目前只做占位规划，不负责选型号。 */
        public final BlockPos3 supply;
        /** 管线排的线格（每台机器正上方/背面一格）——线缆 / 蒸汽管等。 */
        public final List<BlockPos3> lines;

        Row(int index, List<BlockPos3> machines, BlockPos3 supply, List<BlockPos3> lines) {
            this.index = index;
            this.machines = Collections.unmodifiableList(machines);
            this.supply = supply;
            this.lines = Collections.unmodifiableList(lines);
        }
    }

    public static final class Plan {
        public final List<Row> rows;
        public final String failureReason;
        public final ForgeDirection facing;
        public final int machineY;
        public final int rowMax;

        Plan(List<Row> rows, String failureReason, ForgeDirection facing, int machineY, int rowMax) {
            this.rows = rows == null ? Collections.emptyList() : Collections.unmodifiableList(rows);
            this.failureReason = failureReason == null ? "" : failureReason;
            this.facing = facing;
            this.machineY = machineY;
            this.rowMax = rowMax;
        }

        public boolean success() {
            return failureReason.isEmpty() && !rows.isEmpty();
        }

        public int machineCount() {
            int n = 0;
            for (Row r : rows) n += r.machines.size();
            return n;
        }
    }

    public static Plan plan(AreaBox box, int machineY, BuildDevice device, int count,
                            ForgeDirection facing, BuildWorldView view) {
        return plan(box, machineY, device, count, facing, view, Collections.emptyList(), DEFAULT_ROW_MAX);
    }

    public static Plan plan(AreaBox box, int machineY, BuildDevice device, int count,
                            ForgeDirection facing, BuildWorldView view,
                            Collection<BlockPos3> obstacles, int rowMax) {
        return planFrom(box, machineY, device, count, facing, view, obstacles, rowMax, 0);
    }

    /**
     * 从第 {@code startRow} 排（0-based：0 = 贴着区角的第 1 排）开始排，给「找空排」用：
     * 已登记的排会把它的格放进 {@code obstacles}，直接从下一个排号开始试。
     */
    public static Plan planFrom(AreaBox box, int machineY, BuildDevice device, int count,
                                ForgeDirection facing, BuildWorldView view,
                                Collection<BlockPos3> obstacles, int rowMax, int startRow) {
        if (box == null || device == null || view == null) return fail("缺少参数", facing, machineY, rowMax);
        int firstRow = Math.max(0, startRow);
        int want = Math.max(1, count);
        int perRowMax = Math.max(1, rowMax);
        ForgeDirection f = facing == null ? ForgeDirection.SOUTH : facing;
        boolean alongX;
        int step;          // 沿 facing 方向的步进
        int origin;        // 第一排泄管排所在的坐标（沿 facing 轴）
        int axisMin;
        int axisMax;
        int cap;           // 沿排轴（去掉供能机那一列之后）能放几台
        if (f == ForgeDirection.SOUTH || f == ForgeDirection.NORTH) {
            alongX = true;
            step = f == ForgeDirection.SOUTH ? 1 : -1;
            origin = f == ForgeDirection.SOUTH ? box.minZ : box.maxZ;
            axisMin = box.minX;
            axisMax = box.maxX;
            cap = axisMax - axisMin; // 最左一列留给供能机
        } else if (f == ForgeDirection.EAST || f == ForgeDirection.WEST) {
            alongX = false;
            step = f == ForgeDirection.EAST ? 1 : -1;
            origin = f == ForgeDirection.EAST ? box.minX : box.maxX;
            axisMin = box.minZ;
            axisMax = box.maxZ;
            cap = axisMax - axisMin;
        } else {
            return fail("机器朝向必须是 NORTH / SOUTH / EAST / WEST", f, machineY, rowMax);
        }
        if (cap < 1) return fail("工作区太窄：沿排方向至少要 2 格（1 格供能机列 + 机器列）", f, machineY, rowMax);
        int perRow = Math.min(perRowMax, cap);

        List<Row> rows = new ArrayList<>();
        int remaining = want;
        int r = firstRow;
        while (remaining > 0) {
            int utilCoord = origin + step * (5 * r);   // 管线排（沿 facing 轴）
            int machCoord = origin + step * (5 * r + 1); // 机器排
            int limitLow = alongX ? box.minZ : box.minX;
            int limitHigh = alongX ? box.maxZ : box.maxX;
            if (machCoord < limitLow || machCoord > limitHigh) {
                return fail("工作区沿朝向方向放不下第 " + (r + 1) + " 排（需要至少 "
                        + (5 * r + 2) + " 格，当前只有 " + (limitHigh - limitLow + 1) + " 格）；扩大工作区或减少数量",
                        f, machineY, rowMax);
            }
            int take = Math.min(perRow, remaining);
            List<BlockPos3> machines = new ArrayList<>();
            List<BlockPos3> lines = new ArrayList<>();
            BlockPos3 supply = alongX ? new BlockPos3(axisMin, machineY, utilCoord)
                    : new BlockPos3(utilCoord, machineY, axisMin);
            if (!usable(view, box, machineY, supply, obstacles)) {
                return fail("第 " + (r + 1) + " 排的供能机位不可放 @" + supply.x + "," + supply.y + "," + supply.z
                        + "（被占 / 未加载 / 受保护 / 下方不是空气）", f, machineY, rowMax);
            }
            for (int i = 0; i < take; i++) {
                BlockPos3 p = alongX ? new BlockPos3(axisMin + 1 + i, machineY, machCoord)
                        : new BlockPos3(machCoord, machineY, axisMin + 1 + i);
                if (!usable(view, box, machineY, p, obstacles)) {
                    return fail("第 " + (r + 1) + " 排的第 " + (i + 1) + " 格不可放 @" + p.x + "," + p.y + "," + p.z
                            + "（被占 / 未加载 / 受保护 / 下方不是空气）", f, machineY, rowMax);
                }
                BlockPos3 linePos = alongX ? new BlockPos3(p.x, machineY, utilCoord)
                        : new BlockPos3(utilCoord, machineY, p.z);
                if (!usable(view, box, machineY, linePos, obstacles)) {
                    return fail("第 " + (r + 1) + " 排的第 " + (i + 1) + " 个管线格不可放 @" + linePos.x + ","
                            + linePos.y + "," + linePos.z + "（被占 / 未加载 / 受保护）", f, machineY, rowMax);
                }
                machines.add(p);
                lines.add(linePos);
            }
            rows.add(new Row(r + 1, machines, supply, lines));
            remaining -= take;
            r++;
        }
        return new Plan(rows, "", f, machineY, rowMax);
    }

    /**
     * 线方向：供能设备/线缆这一排从最左往右的方向（同时是供能设备的朝向）。
     * 机器朝 NORTH/SOUTH 时机器排在 Z 方向、管线排沿 X 从左往右 → EAST；
     * 机器朝 EAST/WEST 时管线排沿 Z 方向 → SOUTH。
     */
    public static ForgeDirection lineDirection(ForgeDirection facing) {
        if (facing == ForgeDirection.EAST || facing == ForgeDirection.WEST) return ForgeDirection.SOUTH;
        return ForgeDirection.EAST;
    }

    /** 一条排最多能放几台机器（整排容量 = min(rowMax, 选区沿排方向的可用列数)）。 */
    public static int rowCapacity(AreaBox box, ForgeDirection facing, int rowMax) {
        if (box == null || facing == null) return 0;
        int cap;
        if (facing == ForgeDirection.SOUTH || facing == ForgeDirection.NORTH) cap = box.maxX - box.minX;
        else if (facing == ForgeDirection.EAST || facing == ForgeDirection.WEST) cap = box.maxZ - box.minZ;
        else return 0;
        if (cap < 1) return 0;
        return Math.min(Math.max(1, rowMax), cap);
    }

    /**
     * 从第 0 排起，几何上最多还能试到第几排（0-based，「找空排」的搜索上界）。
     * 第 r 排（机排）在沿朝向轴的第 5r+2 格 → 需要深度 ≥ 5r+2 → r ≤ (depth-2)/5。
     */
    public static int maxStartRow(AreaBox box, ForgeDirection facing) {
        if (box == null || facing == null) return 0;
        int depth;
        if (facing == ForgeDirection.SOUTH || facing == ForgeDirection.NORTH) depth = box.maxZ - box.minZ + 1;
        else if (facing == ForgeDirection.EAST || facing == ForgeDirection.WEST) depth = box.maxX - box.minX + 1;
        else return 0;
        return Math.max(0, (depth - 2) / 5);
    }

    /**
     * 排式布局的单格可用性（给 BuildOrderManager 在「下一台」复核时用）：
     * 可替换、下面一层是空气（留漏斗）、不压玩家、不受保护、已加载。排内相邻是故意的 → 不做间距检查。
     */
    public static boolean usableCell(AreaBox box, int y, BuildWorldView view, BlockPos3 p) {
        if (box == null || view == null || p == null) return false;
        return usable(view, box, y, p, Collections.emptyList());
    }

    /**
     * 同上 {@link #usableCell}，但<b>不看「玩家正站在这个格子里」</b>：
     * 待建队列里的下一台如果玩家刚好站在那，不应该把这台丢掉（他会走开，然后正常放）。
     * 实测：可达最近选点走到 328 后面，329 被「不再可用」跳过 → 最后 1 台退了 AUTO 放歪。
     */
    public static boolean usableCellPending(AreaBox box, int y, BuildWorldView view, BlockPos3 p) {
        return usableCellPending(box, y, view, p, false);
    }

    /**
     * 同上；{@code ignoreBelowAir=true} 时允许机器正下方暂时有一块「临时支撑块」（排式工序先垫支撑再放机器，
     * 建完由自动拆除撤掉）。判断下面那块是不是我们的支撑块由调用方做。
     */
    public static boolean usableCellPending(AreaBox box, int y, BuildWorldView view, BlockPos3 p,
                                            boolean ignoreBelowAir) {
        if (box == null || view == null || p == null) return false;
        if (p.x < box.minX || p.x > box.maxX || p.z < box.minZ || p.z > box.maxZ) return false;
        if (y < box.minY || y > box.maxY) return false;
        if (!view.isLoaded(p.x, p.y, p.z) || !view.isLoaded(p.x, p.y - 1, p.z)) return false;
        if (!TerrainSampler.permitsPlacement(box, view, p.x, p.y, p.z)) return false;
        if (!view.isReplaceable(p.x, p.y, p.z) || view.isLiquid(p.x, p.y, p.z)) return false;
        if (!ignoreBelowAir && !view.isAir(p.x, p.y - 1, p.z)) return false; // 下面一层必须空着（留给漏斗）
        return true;
    }

    private static Plan fail(String reason, ForgeDirection f, int machineY, int rowMax) {
        return new Plan(null, reason, f, machineY, rowMax);
    }

    /** 单格可用性：可替换空气、下面一层是空气（留漏斗位）、不压玩家、不被保护、已加载、不在障碍里。 */
    private static boolean usable(BuildWorldView view, AreaBox box, int y, BlockPos3 p, Collection<BlockPos3> obstacles) {
        if (p.x < box.minX || p.x > box.maxX || p.z < box.minZ || p.z > box.maxZ) return false;
        if (y < box.minY || y > box.maxY) return false;
        if (!view.isLoaded(p.x, p.y, p.z) || !view.isLoaded(p.x, p.y - 1, p.z)) return false;
        if (!TerrainSampler.permitsPlacement(box, view, p.x, p.y, p.z)) return false;
        if (!view.isReplaceable(p.x, p.y, p.z) || view.isLiquid(p.x, p.y, p.z)) return false;
        if (!view.isAir(p.x, p.y - 1, p.z)) return false; // 下面一层必须空着（留给漏斗）
        if (view.isPlayerAt(p.x, p.y, p.z) || view.isPlayerAt(p.x, p.y + 1, p.z)) return false;
        if (obstacles != null) {
            for (BlockPos3 o : obstacles) {
                if (o != null && o.x == p.x && o.y == p.y && o.z == p.z) return false;
            }
        }
        return true;
    }
}
