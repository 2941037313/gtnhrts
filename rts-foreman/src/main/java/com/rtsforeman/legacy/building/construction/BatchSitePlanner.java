package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * S1 批量选址：在整平后的 {@code placeY} 平面上为 {@code count} 台设备找一组「成排 / 方阵」的可用位置。
 *
 * <p>先用 {@link SiteSelector#select} 找到离玩家最近的第一台锚点位置，再沿与设备朝向垂直的方向
 * 以 {@code 1 格设备 + spacing 格通道} 的步长铺开（{@link Layout#ROW} 一行，{@link Layout#GRID} 方阵）。
 * 同一批设备使用锚点的朝向（面向玩家 / 固定），保证「朝向一致」。每一格都必须通过和单台选址相同的
 * 可用性检查（加载、可替换、有支撑、不压玩家、不受保护、与障碍物和本批其它机器保持间距），
 * 并且所有 count 个位置都有效才返回成功（要么一起下，要么不动手）。</p>
 *
 * <p>纯逻辑：只用 {@link BuildWorldView} 与坐标列表，便于无头单测。</p>
 */
public final class BatchSitePlanner {
    private BatchSitePlanner() {}

    public enum Layout {
        AUTO,
        ROW,
        GRID;

        public String label() {
            switch (this) {
                case ROW:
                    return RtsI18n.zhEn("一行", "Row");
                case GRID:
                    return RtsI18n.zhEn("方阵", "Grid");
                case AUTO:
                default:
                    return RtsI18n.zhEn("自动", "Auto");
            }
        }

        public static Layout parse(String raw) {
            if (raw == null) return AUTO;
            try {
                return Layout.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return AUTO;
            }
        }
    }

    /** 批量选址结果：成功时 sites.size()==count；失败时 failureReason 给出原因。 */
    public static final class Selection {
        public final List<BuildOrder.Site> sites;
        public final String failureReason;
        /** 实际成功的布局（AUTO 时说明最终用的哪一种）；失败为 null。 */
        public final Layout usedLayout;
        /** 所有尝试中最多能凑出的可用位置数（失败提示用）。 */
        public final int bestFound;

        private Selection(List<BuildOrder.Site> sites, String failureReason, Layout usedLayout, int bestFound) {
            this.sites = sites == null ? Collections.emptyList() : Collections.unmodifiableList(sites);
            this.failureReason = failureReason == null ? "" : failureReason;
            this.usedLayout = usedLayout;
            this.bestFound = bestFound;
        }

        public boolean success() {
            return !sites.isEmpty() && sites.size() > 0 && (failureReason == null || failureReason.isEmpty());
        }
    }

    public static Selection plan(AreaBox box, int placeY, BuildDevice device, int count,
                                 BlockPos3 origin, BuildWorldView view, Collection<BlockPos3> obstacles) {
        return plan(box, placeY, device, count, origin, view, obstacles, SiteSelector.DEFAULT_SPACING, Layout.AUTO);
    }

    /**
     * @param count  需要的设备台数（≥1）
     * @param origin 玩家脚底位置（决定锚点与朝向）；可空 = 用选区中心
     */
    public static Selection plan(AreaBox box, int placeY, BuildDevice device, int count,
                                 BlockPos3 origin, BuildWorldView view, Collection<BlockPos3> obstacles,
                                 int spacing, Layout layout) {
        if (box == null || device == null || view == null) {
            return new Selection(null, RtsI18n.zhEn("选址参数缺失", "Missing site selection input"), null, 0);
        }
        int want = Math.max(1, count);
        Layout mode = layout == null ? Layout.AUTO : layout;
        int gap = Math.max(0, spacing);
        SiteSelector.Selection anchorSel = SiteSelector.select(box, placeY, device, origin, view, obstacles,
                gap, SiteSelector.DEFAULT_MAX_CANDIDATES);
        if (!anchorSel.success()) {
            return new Selection(null, anchorSel.failureReason, null, 0);
        }
        BuildOrder.Site anchor = anchorSel.site;
        // 朝向一致：整批都沿用锚点的朝向（面向玩家时的那个方向 / 固定朝向 / 无朝向）。
        ForgeDirection facing = anchor.facing == null ? ForgeDirection.UNKNOWN : anchor.facing;
        int step = Math.max(1, Math.max(device.sizeX, device.sizeZ)) + gap;

        int best = 0;
        List<BuildOrder.Site> found = null;
        Layout used = null;
        int primary = primaryAxis(facing);

        if (mode == Layout.AUTO || mode == Layout.ROW) {
            for (int ai = 0; ai < 2 && found == null; ai++) {
                int axis = ai == 0 ? primary : 1 - primary;
                int[] dir = axisStep(axis);
                for (int sign = -1; sign <= 1 && found == null; sign += 2) {
                    for (int shift = 0; shift < want && found == null; shift++) {
                        int dx = dir[0] * sign * step, dz = dir[1] * sign * step;
                        Attempt a = attempt(box, placeY, device, want, anchor, facing, origin, view, obstacles, gap,
                                shift, want, dx, dz, 0, 0);
                        if (a.valid > best) best = a.valid;
                        if (a.sites != null) {
                            found = a.sites;
                            used = Layout.ROW;
                        }
                    }
                }
            }
        }
        if (found == null && (mode == Layout.AUTO || mode == Layout.GRID)) {
            int cols = (int) Math.ceil(Math.sqrt(want));
            int rows = (want + cols - 1) / cols;
            for (int ai = 0; ai < 2 && found == null; ai++) {
                int axis = ai == 0 ? primary : 1 - primary;
                int[] dirA = axisStep(axis);
                int[] dirB = axisStep(1 - axis);
                for (int signA = -1; signA <= 1 && found == null; signA += 2) {
                    for (int signB = -1; signB <= 1 && found == null; signB += 2) {
                        for (int shiftCol = 0; shiftCol < cols && found == null; shiftCol++) {
                            Attempt a = attempt(box, placeY, device, want, anchor, facing, origin, view, obstacles, gap,
                                    shiftCol, cols, dirA[0] * signA * step, dirA[1] * signA * step,
                                    dirB[0] * signB * step, dirB[1] * signB * step);
                            if (a.valid > best) best = a.valid;
                            if (a.sites != null) {
                                found = a.sites;
                                used = Layout.GRID;
                            }
                        }
                    }
                }
            }
        }
        if (found != null) {
            return new Selection(found, "", used, want);
        }
        String reason;
        if (best <= 0) {
            reason = RtsI18n.zhEn("选区内放不下 " + want + " 台" + device.displayName + "：找不到第二个可用空位（需要留 "
                            + gap + " 格通道；可扩大选区、减少数量或清理障碍）",
                    "Cannot fit " + want + " " + device.displayName + " in the area: no second usable spot "
                            + "(a " + gap + "-block gap is required; enlarge the area, reduce the count, or clear obstacles)");
        } else {
            reason = RtsI18n.zhEnf("选区内最多只能排下 %d/%d 台%s（需要留通道；可减少数量、扩大选区或清理障碍）",
                    "Only %d/%d %s fit in the area (a gap is required; reduce the count, enlarge the area or clear obstacles)",
                    best, want, device.displayName);
        }
        return new Selection(null, reason, null, best);
    }

    /** 与设备朝向垂直的轴（让机器并排、正面一致朝外）：面朝东西 → 沿 Z 排，面朝南北 → 沿 X 排。 */
    private static int primaryAxis(ForgeDirection facing) {
        if (facing == ForgeDirection.EAST || facing == ForgeDirection.WEST) return 1;
        return 0;
    }

    /** 给定轴的方向单位向量（0=X，1=Z）。 */
    private static int[] axisStep(int axis) {
        if (axis == 0) return new int[]{1, 0};
        return new int[]{0, 1};
    }

    /**
     * 尝试一种排列：第 i 个位置 = anchor + (i%cols - shift)*列步长 + (i/cols)*行步长。
     * 锚点（i == shift）本身必定在排列中且合法（已由 {@link SiteSelector} 验证）。
     */
    private static Attempt attempt(AreaBox box, int placeY, BuildDevice device, int want, BuildOrder.Site anchor,
                                   ForgeDirection facing, BlockPos3 origin, BuildWorldView view,
                                   Collection<BlockPos3> obstacles, int gap,
                                   int shift, int cols, int stepAx, int stepAz, int rowDx, int rowDz) {
        List<BlockPos3> chosen = new ArrayList<>();
        chosen.add(anchor.pos);
        List<BlockPos3> indexed = new ArrayList<>(Collections.nCopies(want, (BlockPos3) null));
        indexed.set(shift, anchor.pos);
        int valid = 1;
        for (int i = 0; i < want; i++) {
            if (i == shift) continue; // anchor itself
            int col = i % cols;
            int row = i / cols;
            int x = anchor.pos.x + (col - shift) * stepAx + row * rowDx;
            int z = anchor.pos.z + (col - shift) * stepAz + row * rowDz;
            BlockPos3 pos = new BlockPos3(x, placeY, z);
            if (blocked(box, placeY, device, view, obstacles, gap, chosen, pos)) continue;
            chosen.add(pos);
            indexed.set(i, pos);
            valid++;
        }
        if (valid < want) return new Attempt(valid, null);
        List<BuildOrder.Site> sites = new ArrayList<>(want);
        for (BlockPos3 pos : indexed) sites.add(new BuildOrder.Site(pos, facing));
        return new Attempt(valid, sites);
    }

    private static final class Attempt {
        final int valid;
        final List<BuildOrder.Site> sites;

        Attempt(int valid, List<BuildOrder.Site> sites) {
            this.valid = valid;
            this.sites = sites;
        }
    }

    /** 某一格是否仍然可用（批量里已规划好的后续位置在放置前复核；不检查与其它待建位置的关系）。 */
    public static boolean isUsable(AreaBox box, int placeY, BuildDevice device, BuildWorldView view,
                                   Collection<BlockPos3> obstacles, int spacing, BlockPos3 pos) {
        if (box == null || device == null || view == null || pos == null || pos.y != placeY) return false;
        return !blocked(box, placeY, device, view, obstacles, Math.max(0, spacing), Collections.emptyList(), pos);
    }

    /** 与 {@link SiteSelector} 相同的单格可用性检查 + 与本批已选位置的间距检查。 */
    private static boolean blocked(AreaBox box, int placeY, BuildDevice device, BuildWorldView view,
                                   Collection<BlockPos3> obstacles, int gap, List<BlockPos3> chosen, BlockPos3 pos) {
        if (pos.x < box.minX || pos.x > box.maxX || pos.z < box.minZ || pos.z > box.maxZ) return true;
        if (pos.y < box.minY || pos.y > box.maxY) return true;
        if (!view.isLoaded(pos.x, pos.y, pos.z) || !view.isLoaded(pos.x, pos.y - 1, pos.z)) return true;
        if (!TerrainSampler.permitsPlacement(box, view, pos.x, pos.y, pos.z)) return true;
        if (!view.isReplaceable(pos.x, pos.y, pos.z) || view.isLiquid(pos.x, pos.y, pos.z)) return true;
        if (device.requiresSupportBelow && !view.isSolidSupport(pos.x, pos.y - 1, pos.z)) return true;
        if (view.isPlayerAt(pos.x, pos.y, pos.z) || view.isPlayerAt(pos.x, pos.y + 1, pos.z)) return true;
        if (violatesSpacing(pos, obstacles, gap)) return true;
        for (BlockPos3 other : chosen) {
            if (Math.abs(other.x - pos.x) <= gap && Math.abs(other.y - pos.y) <= gap
                    && Math.abs(other.z - pos.z) <= gap) return true;
        }
        return false;
    }

    private static boolean violatesSpacing(BlockPos3 pos, Collection<BlockPos3> obstacles, int spacing) {
        if (obstacles == null || obstacles.isEmpty() || spacing <= 0) return false;
        for (BlockPos3 o : obstacles) {
            if (o == null) continue;
            if (Math.abs(o.x - pos.x) <= spacing && Math.abs(o.y - pos.y) <= spacing
                    && Math.abs(o.z - pos.z) <= spacing) return true;
        }
        return false;
    }
}
