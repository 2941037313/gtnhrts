package com.gtnhrts.building.projection;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/** 只合并世界标记的表面，不改名单中的坐标、名称或区域。 */
record AccessOverlayMesh(List<Face> faces) {
    static final AccessOverlayMesh EMPTY = new AccessOverlayMesh(List.of());
    private static final double PAD = 0.01;
    private static final int BEFORE = 1, AFTER = 2, BOTH = BEFORE | AFTER;
    // 低两位记录白名单在切面两侧的占用，高两位记录黑名单。
    private static final int ALLOW = 0, DENY = 2;

    record Pair(AccessOverlayMesh allowed, AccessOverlayMesh denied) {}

    static AccessOverlayMesh build(Set<BlockPos3> blocks, List<Region> regions) {
        return buildPair(blocks, regions, Set.of(), List.of()).allowed();
    }

    static Pair buildPair(Set<BlockPos3> allowed, List<Region> allowedRegions,
                          Set<BlockPos3> denied, List<Region> deniedRegions) {
        List<Face> green = new ArrayList<>(), red = new ArrayList<>();
        for (Axis axis : Axis.values()) {
            var planes = new TreeMap<Long, List<Span>>();
            index(planes, axis, allowed, allowedRegions, ALLOW);
            index(planes, axis, denied, deniedRegions, DENY);
            Set<Span> active = new HashSet<>();
            planes.forEach((n, changes) -> {
                active.addAll(changes);
                new Plane(axis, n, cuts(active, true), cuts(active, false), green, red).draw(active);
                active.removeIf(span -> span.end == n);
            });
        }
        return new Pair(new AccessOverlayMesh(List.copyOf(green)), new AccessOverlayMesh(List.copyOf(red)));
    }

    boolean isEmpty() {
        return faces.isEmpty();
    }

    // 三个方向都用 [start, end) 表示方块范围。只在区域起止处切片，大框不会逐格展开。
    private record Span(long start, long end, long u0, long u1, long v0, long v1, int shift) {}

    private static void index(TreeMap<Long, List<Span>> planes, Axis axis, Set<BlockPos3> blocks,
                              List<Region> regions, int shift) {
        for (BlockPos3 p : blocks) add(planes, axis, p.x, p.y, p.z, p.x, p.y, p.z, shift);
        for (Region r : regions) add(planes, axis, r.minX, r.minY, r.minZ, r.maxX, r.maxY, r.maxZ, shift);
    }

    private static void add(TreeMap<Long, List<Span>> planes, Axis axis, long x, long y, long z,
                            long maxX, long maxY, long maxZ, int shift) {
        Span span = switch (axis) {
            case X -> new Span(x, maxX + 1, y, maxY + 1, z, maxZ + 1, shift);
            case Y -> new Span(y, maxY + 1, z, maxZ + 1, x, maxX + 1, shift);
            case Z -> new Span(z, maxZ + 1, x, maxX + 1, y, maxY + 1, shift);
        };
        planes.computeIfAbsent(span.start, k -> new ArrayList<>()).add(span);
        planes.computeIfAbsent(span.end, k -> new ArrayList<>()).add(span);
    }

    private static long[] cuts(Set<Span> active, boolean alongU) {
        long[] coords = new long[active.size() * 2];
        int i = 0;
        for (Span span : active) {
            coords[i++] = alongU ? span.u0 : span.v0;
            coords[i++] = alongU ? span.u1 : span.v1;
        }
        return Arrays.stream(coords).sorted().distinct().toArray();
    }

    /** 用切面两侧的占用情况区分外表面和同色区域间的内部接缝。 */
    private record Plane(Axis axis, long n, long[] u, long[] v, List<Face> green, List<Face> red) {
        // 只保留相邻三行。数组两端留空，方便判断区域外缘。
        void draw(Set<Span> active) {
            int[] below = new int[u.length + 1], row = new int[u.length + 1], above = new int[u.length + 1];
            for (int j = 0; j < v.length; j++) {
                Arrays.fill(above, 0);
                for (Span span : active) {
                    if (v[j] < span.v0 || v[j] >= span.v1) continue;
                    int sides = (span.start < n ? BEFORE : 0) | (span.end > n ? AFTER : 0);
                    int from = Arrays.binarySearch(u, span.u0), to = Arrays.binarySearch(u, span.u1);
                    for (int i = from + 1; i <= to; i++) above[i] |= sides << span.shift;
                }
                if (j > 0) addRow(j, below, row, above);
                int[] reuse = below;
                below = row;
                row = above;
                above = reuse;
            }
        }

        /** 一段连续的黑白交界面只画一次。看整段两端，避免逐格点选时内框中央串色。 */
        private void addRow(int j, int[] below, int[] row, int[] above) {
            for (int start = 1, end; start < u.length; start = end) {
                end = start + 1;
                while (end < u.length && row[end] == row[start]) end++;
                int white = row[start] & BOTH, black = row[start] >> DENY;
                if (row[start] == 0 || white == BOTH || black == BOTH) continue;
                boolean innerWhite = white != 0 && black != 0
                        && ((row[start - 1] >> DENY) == BOTH || (row[end] >> DENY) == BOTH);
                int shift = black == 0 || innerWhite ? ALLOW : DENY;
                int side = shift == ALLOW ? white : black;
                List<Face> faces = shift == ALLOW ? green : red;
                // 三个朝向轮换，各自只画平行于 u 轴的两条边，每条转角棱线只出现一次。
                for (int i = start; i < end; i++) {
                    double left = margin(row[i - 1] >> shift, side), right = margin(row[i + 1] >> shift, side);
                    double bottom = margin(below[i] >> shift, side), top = margin(above[i] >> shift, side);
                    faces.add(new Face(axis, n + (side == BEFORE ? PAD : -PAD),
                            u[i - 1] - left, u[i] + right, v[j - 1] - bottom, v[j] + top,
                            bottom != 0, top != 0));
                }
            }
        }
    }

    /** 凸角向外延伸，凹角往回收，平面相接处不留缝也不画线。 */
    private static double margin(int neighbor, int side) {
        if ((neighbor & side) == 0) return PAD;
        return (neighbor & BOTH) == BOTH ? -PAD : 0;
    }

    enum Axis { X, Y, Z }

    record Face(Axis normal, double plane, double u0, double u1, double v0, double v1,
                boolean bottomEdge, boolean topEdge) {}
}
