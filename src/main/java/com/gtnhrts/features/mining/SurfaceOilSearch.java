package com.gtnhrts.features.mining;

import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 只用地面实测的油面和岸边规划最后一段，远处的喷口坐标只负责指方向。 */
final class SurfaceOilSearch {
    private SurfaceOilSearch() {}

    static final int RADIUS = 1024;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    static long distanceSq(BlockPos3 a, BlockPos3 b) {
        long dx = (long) a.x - b.x, dz = (long) a.z - b.z;
        return dx * dx + dz * dz;
    }

    /** 只生成转弯点。相邻两圈的扫描带要有重叠，边界处再走完最后一条边。 */
    static List<BlockPos3> turns(BlockPos3 center, int chunks) {
        int step = Math.max(2, Math.min(6, chunks)) * 16;
        var points = new ArrayList<BlockPos3>();
        int previous = 0;
        while (previous < RADIUS) {
            int r = Math.min(RADIUS, previous + step);
            points.add(center.offset(r, 0, -previous));
            points.add(center.offset(r, 0, r));
            points.add(center.offset(-r, 0, r));
            points.add(center.offset(-r, 0, -r));
            previous = r;
        }
        points.add(center.offset(RADIUS, 0, -RADIUS));
        return List.copyOf(points);
    }

    /** 途中只需接近拐点；此目标不代表已经找到石油或落地。 */
    record Approach(int x, int z, int radius) implements Goal {
        @Override public boolean isInGoal(int px, int py, int pz) {
            return Math.abs(px - x) <= radius && Math.abs(pz - z) <= radius;
        }
        @Override public BlockPos3 approachFrom(BlockPos3 start) { return new BlockPos3(x, start.y, z); }
        @Override public double heuristic(int px, int py, int pz) {
            return Goals.blockHeuristic(Math.max(0, Math.abs(px - x) - radius), 0, Math.max(0, Math.abs(pz - z) - radius));
        }
    }

    interface Surface {
        /** 未加载或不是地表油面时返回 -1。 */
        int oil(int x, int z);
        /** 只接受地表干燥、无危险的站位。 */
        int feet(int x, int z);
    }

    /** 沿相连的油面寻找真实边缘。喷口可以高于池面，不把油柱顶端当作站位。 */
    static Set<BlockPos3> banks(Surface surface, BlockPos3 point) {
        int top = surface.oil(point.x, point.z);
        if (top < 1) return Set.of();
        var pending = new ArrayDeque<BlockPos3>();
        pending.add(new BlockPos3(point.x, top, point.z));
        var visited = new HashSet<Long>();
        visited.add(BlockPos3.longHash(point.x, 0, point.z));
        var result = new LinkedHashSet<BlockPos3>();
        while (!pending.isEmpty()) {
            var cell = pending.removeFirst();
            for (int[] d : SIDES) {
                int x = cell.x + d[0], z = cell.z + d[1];
                if (Math.abs(x - point.x) > 32 || Math.abs(z - point.z) > 32) continue;
                if (!visited.add(BlockPos3.longHash(x, 0, z))) continue;
                int y = surface.oil(x, z);
                if (y > 0) {
                    pending.add(new BlockPos3(x, y, z));
                } else {
                    int feet = surface.feet(x, z);
                    if (feet > 0 && Math.abs(feet - cell.y - 1) <= 3) result.add(new BlockPos3(x, feet, z));
                }
            }
        }
        return result;
    }

    static final class Shore implements Goal {
        private final Set<BlockPos3> banks;
        private final BlockPos3 pool;
        private final int minX, maxX, minZ, maxZ, minY, maxY;

        Shore(BlockPos3 pool, Set<BlockPos3> banks) {
            if (banks.isEmpty()) throw new IllegalArgumentException("No dry shore");
            this.pool = pool;
            this.banks = Set.copyOf(banks);
            var xs = banks.stream().mapToInt(p -> p.x).summaryStatistics();
            var ys = banks.stream().mapToInt(p -> p.y).summaryStatistics();
            var zs = banks.stream().mapToInt(p -> p.z).summaryStatistics();
            minX = xs.getMin(); maxX = xs.getMax();
            minY = ys.getMin(); maxY = ys.getMax();
            minZ = zs.getMin(); maxZ = zs.getMax();
        }

        @Override public boolean requiresGround() { return true; }
        @Override public boolean canStopAt(StopView world, int x, int y, int z) {
            return world != null && Goal.super.canStopAt(world, x, y, z) && world.isSafeGround(x, y, z);
        }
        @Override public boolean isInGoal(int x, int y, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ && y >= minY && y <= maxY
                    && banks.contains(new BlockPos3(x, y, z));
        }
        @Override public BlockPos3 approachFrom(BlockPos3 start) {
            return banks.stream().min(Comparator.comparingDouble(p -> p.distSq(start))).orElseThrow();
        }
        @Override public double heuristic(int x, int y, int z) {
            return Goals.blockHeuristic(Math.max(minX - x, Math.max(0, x - maxX)),
                    Math.max(minY - y, Math.min(0, maxY - y)), Math.max(minZ - z, Math.max(0, z - maxZ)));
        }
        @Override public String toString() { return "Oil shore " + pool; }
    }
}
