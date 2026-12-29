package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * 在整平后的选区平面（{@code placeY = y0 + 1}）上找第一个可用空位。
 *
 * <p>条件：目标格可替换（空气/草等）、下方一格为实心支撑、不与玩家碰撞、不受保护（黑名单/产线/机器区准入）、
 * 与已有站点/投影/其它订单选址至少间隔 {@code spacing} 格（默认 1 格，即 Chebyshev 距离 ≥ 2）；
 * 候选从玩家（或选区中心）由近到远检查，最多检查 {@code maxCandidates} 个。</p>
 *
 * <p>纯逻辑：依赖 {@link BuildWorldView} 与障碍物坐标列表，不直接依赖 Minecraft 运行时。</p>
 */
public final class SiteSelector {
    private SiteSelector() {
    }

    public static final int DEFAULT_SPACING = 1;
    public static final int DEFAULT_MAX_CANDIDATES = 2048;

    public enum RejectReason {
        UNLOADED,
        NOT_REPLACEABLE,
        NO_SUPPORT,
        PROTECTED,
        PLAYER,
        SPACING;

        public String label() {
            switch (this) {
                case UNLOADED:
                    return RtsI18n.zhEn("未加载", "unloaded");
                case NOT_REPLACEABLE:
                    return RtsI18n.zhEn("被占用", "occupied");
                case NO_SUPPORT:
                    return RtsI18n.zhEn("无支撑", "no support");
                case PROTECTED:
                    return RtsI18n.zhEn("受保护", "protected");
                case PLAYER:
                    return RtsI18n.zhEn("压玩家", "player");
                case SPACING:
                    return RtsI18n.zhEn("间距不足", "spacing");
                default:
                    return name();
            }
        }
    }

    /** 选址结果：成功时 {@link #site} 非空；失败时 {@link #failureReason} 给出原因与计数。 */
    public static final class Selection {
        public final BuildOrder.Site site;
        public final String failureReason;
        public final int candidatesChecked;
        public final Map<RejectReason, Integer> rejectCounts;

        private Selection(BuildOrder.Site site, String failureReason, int candidatesChecked,
                          Map<RejectReason, Integer> rejectCounts) {
            this.site = site;
            this.failureReason = failureReason == null ? "" : failureReason;
            this.candidatesChecked = candidatesChecked;
            this.rejectCounts = Collections.unmodifiableMap(rejectCounts);
        }

        public boolean success() {
            return site != null;
        }
    }

    public static Selection select(AreaBox box, int placeY, BuildDevice device, BlockPos3 origin,
                                   BuildWorldView view, Collection<BlockPos3> obstacles) {
        return select(box, placeY, device, origin, view, obstacles, DEFAULT_SPACING, DEFAULT_MAX_CANDIDATES);
    }

    public static Selection select(AreaBox box, int placeY, BuildDevice device, BlockPos3 origin,
                                   BuildWorldView view, Collection<BlockPos3> obstacles,
                                   int spacing, int maxCandidates) {
        Map<RejectReason, Integer> rejects = new EnumMap<>(RejectReason.class);
        if (box == null || device == null || view == null) {
            return failure(RtsI18n.zhEn("选址参数缺失", "Missing site selection input"), 0, rejects);
        }
        if (placeY < 1 || placeY > 255 || placeY < box.minY || placeY > box.maxY) {
            return failure(RtsI18n.zhEnf("放置高度 y=%d 不在选区内（y0+1 需在选区内；整平高度上方需留 1 格）",
                    "Placement y=%d is outside the area (y0+1 must be inside; leave 1 block above the flattened ground)",
                    placeY), 0, rejects);
        }
        final BlockPos3 anchor = origin != null ? origin : new BlockPos3(box.centerX(), placeY, box.centerZ());
        final int cap = Math.max(1, maxCandidates);
        final int gap = Math.max(0, spacing);

        // 用有界最大堆挑出最近的 cap 个候选（避免选区过大时排序全部坐标）。
        PriorityQueue<Candidate> nearest = new PriorityQueue<>(Collections.reverseOrder());
        for (int x = box.minX; x <= box.maxX; x++) {
            for (int z = box.minZ; z <= box.maxZ; z++) {
                Candidate c = new Candidate(x, z, distanceSq(x, placeY, z, anchor));
                if (nearest.size() < cap) {
                    nearest.add(c);
                } else if (c.compareTo(nearest.peek()) < 0) {
                    nearest.poll();
                    nearest.add(c);
                }
            }
        }
        List<Candidate> ordered = new ArrayList<>(nearest);
        ordered.sort(Comparator.naturalOrder());

        int checked = 0;
        for (Candidate c : ordered) {
            checked++;
            final int x = c.x, z = c.z;
            final BlockPos3 pos = new BlockPos3(x, placeY, z);
            if (!view.isLoaded(x, placeY, z) || !view.isLoaded(x, placeY - 1, z)) {
                count(rejects, RejectReason.UNLOADED);
                continue;
            }
            if (!TerrainSampler.permitsPlacement(box, view, x, placeY, z)) {
                count(rejects, RejectReason.PROTECTED);
                continue;
            }
            if (!view.isReplaceable(x, placeY, z) || view.isLiquid(x, placeY, z)) {
                count(rejects, RejectReason.NOT_REPLACEABLE);
                continue;
            }
            if (device.requiresSupportBelow && !view.isSolidSupport(x, placeY - 1, z)) {
                count(rejects, RejectReason.NO_SUPPORT);
                continue;
            }
            if (view.isPlayerAt(x, placeY, z) || view.isPlayerAt(x, placeY + 1, z)) {
                count(rejects, RejectReason.PLAYER);
                continue;
            }
            if (violatesSpacing(pos, obstacles, gap)) {
                count(rejects, RejectReason.SPACING);
                continue;
            }
            ForgeDirection facing = facingFor(device, pos, origin);
            return new Selection(new BuildOrder.Site(pos, facing), "", checked, rejects);
        }
        return failure(buildFailure(checked, rejects), checked, rejects);
    }

    private static Selection failure(String reason, int checked, Map<RejectReason, Integer> rejects) {
        return new Selection(null, reason, checked, rejects);
    }

    private static void count(Map<RejectReason, Integer> rejects, RejectReason reason) {
        rejects.merge(reason, 1, Integer::sum);
    }

    private static String buildFailure(int checked, Map<RejectReason, Integer> rejects) {
        StringBuilder sb = new StringBuilder(RtsI18n.zhEn("选区内没有可用空位", "No usable free site in the area"));
        sb.append(RtsI18n.zhEn("（已检查 ", " (checked ")).append(checked);
        for (Map.Entry<RejectReason, Integer> e : rejects.entrySet()) {
            if (e.getValue() == null || e.getValue() <= 0) continue;
            sb.append(RtsI18n.zhEn("、", ", ")).append(e.getKey().label()).append(' ').append(e.getValue());
        }
        sb.append("）");
        if (checked == 0) {
            sb.append(RtsI18n.zhEn("；选区没有任何可检查的列", "; the area has no columns to check"));
        }
        return sb.toString();
    }

    private static boolean violatesSpacing(BlockPos3 pos, Collection<BlockPos3> obstacles, int spacing) {
        if (obstacles == null || obstacles.isEmpty()) return false;
        for (BlockPos3 o : obstacles) {
            if (o == null) continue;
            if (Math.abs(o.x - pos.x) <= spacing
                    && Math.abs(o.y - pos.y) <= spacing
                    && Math.abs(o.z - pos.z) <= spacing) {
                return true;
            }
        }
        return false;
    }

    private static double distanceSq(int x, int y, int z, BlockPos3 origin) {
        double dx = (x + 0.5D) - (origin.x + 0.5D);
        double dy = y - origin.y;
        double dz = (z + 0.5D) - (origin.z + 0.5D);
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * 解析设备最终朝向：固定朝向直接返回；面向玩家时取「站址 → 玩家」的水平主方向（北/东/南/西）。
     */
    public static ForgeDirection facingFor(BuildDevice device, BlockPos3 pos, BlockPos3 origin) {
        if (device == null) return ForgeDirection.UNKNOWN;
        switch (device.facingPolicy) {
            case FIXED:
                return device.fixedFacing == null ? ForgeDirection.UNKNOWN : device.fixedFacing;
            case PLAYER:
                return facingTowardPlayer(pos, origin);
            case NONE:
            default:
                return ForgeDirection.UNKNOWN;
        }
    }

    public static ForgeDirection facingTowardPlayer(BlockPos3 pos, BlockPos3 origin) {
        if (pos == null || origin == null) return ForgeDirection.NORTH;
        int dx = origin.x - pos.x;
        int dz = origin.z - pos.z;
        if (dx == 0 && dz == 0) return ForgeDirection.NORTH;
        if (Math.abs(dx) >= Math.abs(dz)) return dx > 0 ? ForgeDirection.EAST : ForgeDirection.WEST;
        return dz > 0 ? ForgeDirection.SOUTH : ForgeDirection.NORTH;
    }

    private static final class Candidate implements Comparable<Candidate> {
        final int x;
        final int z;
        final double distSq;

        Candidate(int x, int z, double distSq) {
            this.x = x;
            this.z = z;
            this.distSq = distSq;
        }

        @Override
        public int compareTo(Candidate o) {
            int byDist = Double.compare(distSq, o.distSq);
            if (byDist != 0) return byDist;
            int byX = Integer.compare(x, o.x);
            if (byX != 0) return byX;
            return Integer.compare(z, o.z);
        }
    }
}
