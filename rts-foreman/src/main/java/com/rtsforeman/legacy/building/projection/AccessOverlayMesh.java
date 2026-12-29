package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.PassiveBlacklistStore.Region;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 一种颜色的世界标记快照。只合并绘制，不改名单中的坐标、名称或区域。 */
record AccessOverlayMesh(List<Face> faces, List<Region> boxes) {
    static final AccessOverlayMesh EMPTY = new AccessOverlayMesh(List.of(), List.of());
    private static final double PAD = 0.01;

    static AccessOverlayMesh build(Set<BlockPos3> blocks, List<Region> regions) {
        if (blocks.isEmpty() && regions.isEmpty()) return EMPTY;

        // 逐格点选和框选 1×1×1 可以相邻，甚至重叠。大框沿用原画法，避免展开整个体积。
        Set<BlockPos3> cells = new HashSet<>(blocks);
        List<Region> boxes = new ArrayList<>();
        for (Region r : regions) {
            if (r.minX == r.maxX && r.minY == r.maxY && r.minZ == r.maxZ) {
                cells.add(new BlockPos3(r.minX, r.minY, r.minZ));
            } else {
                boxes.add(r);
            }
        }

        List<Face> faces = new ArrayList<>();
        for (BlockPos3 cell : cells) {
            addSides(faces, cells, cell, Axis.X, Axis.Y, Axis.Z);
            addSides(faces, cells, cell, Axis.Y, Axis.Z, Axis.X);
            addSides(faces, cells, cell, Axis.Z, Axis.X, Axis.Y);
        }
        return new AccessOverlayMesh(List.copyOf(faces), List.copyOf(boxes));
    }

    boolean isEmpty() {
        return faces.isEmpty() && boxes.isEmpty();
    }

    // 对每个朝向只画平行于 u 轴的两条边。三个朝向依次轮换，每条转角棱线恰好画一次。
    private static void addSides(List<Face> faces, Set<BlockPos3> cells, BlockPos3 cell,
                                 Axis normal, Axis u, Axis v) {
        for (int sign = -1; sign <= 1; sign += 2) {
            BlockPos3 outside = normal.step(cell, sign);
            if (cells.contains(outside)) continue;
            double plane = normal.coord(cell) + (sign < 0 ? -PAD : 1 + PAD);
            double left = margin(cells, cell, outside, u, -1);
            double right = margin(cells, cell, outside, u, 1);
            double bottom = margin(cells, cell, outside, v, -1);
            double top = margin(cells, cell, outside, v, 1);
            faces.add(new Face(normal, plane,
                    u.coord(cell) - left, u.coord(cell) + 1.0 + right,
                    v.coord(cell) - bottom, v.coord(cell) + 1.0 + top,
                    bottom != 0, top != 0));
        }
    }

    /** 凸角向外延伸，凹角往回收，平面相接处不留缝也不画线。 */
    private static double margin(Set<BlockPos3> cells, BlockPos3 cell, BlockPos3 outside, Axis axis, int sign) {
        if (!cells.contains(axis.step(cell, sign))) return PAD;
        return cells.contains(axis.step(outside, sign)) ? -PAD : 0;
    }

    enum Axis {
        X(1, 0, 0), Y(0, 1, 0), Z(0, 0, 1);

        private final int dx, dy, dz;

        Axis(int dx, int dy, int dz) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }

        int coord(BlockPos3 p) {
            return dx * p.x + dy * p.y + dz * p.z;
        }

        BlockPos3 step(BlockPos3 p, int sign) {
            return p.offset(sign * dx, sign * dy, sign * dz);
        }
    }

    record Face(Axis normal, double plane, double u0, double u1, double v0, double v1,
                boolean bottomEdge, boolean topEdge) {}
}
