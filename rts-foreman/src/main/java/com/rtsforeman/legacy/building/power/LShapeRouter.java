package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L 形（至多 2 个拐弯、至多 3 段的单调正交折线）候选枚举。
 *
 * <p>对两端 a→b 枚举 3 个轴的 6 种排列（XYZ、XZY、YXZ、YZX、ZXY、ZYX）× 从 a 走 / 从 b 走两种方向，
 * 去重后返回所有「从 a 出发、到 b 结束、每段沿单轴单调走、不含绕路」的折线（含 a、b 两端格）；
 * 反走再反转得到的轴序与正向 6 种重合，所以三维位移都非零时至多 6 条不同折线。
 * 纯几何，不看障碍；由 {@code PowerPlanner} 过滤 OPEN/邻接/共享/线损。</p>
 */
public final class LShapeRouter {
    private static final int[][] AXIS_PERMS = {
            {0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}
    };

    private LShapeRouter() {}

    public static List<List<BlockPos3>> candidates(BlockPos3 a, BlockPos3 b) {
        if (a == null || b == null) throw new IllegalArgumentException("endpoints must not be null");
        Map<String, List<BlockPos3>> unique = new LinkedHashMap<>();
        if (a.equals(b)) {
            List<BlockPos3> single = new ArrayList<>();
            single.add(a);
            unique.put(key(single), single);
            return new ArrayList<>(unique.values());
        }
        for (int[] perm : AXIS_PERMS) {
            add(unique, walk(a, b, perm));
            List<BlockPos3> backward = walk(b, a, perm);
            List<BlockPos3> forward = new ArrayList<>(backward.size());
            for (int i = backward.size() - 1; i >= 0; i--) forward.add(backward.get(i));
            add(unique, forward);
        }
        return new ArrayList<>(unique.values());
    }

    private static void add(Map<String, List<BlockPos3>> unique, List<BlockPos3> path) {
        String k = key(path);
        if (!unique.containsKey(k)) unique.put(k, path);
    }

    private static String key(List<BlockPos3> path) {
        StringBuilder sb = new StringBuilder(path.size() * 12);
        for (BlockPos3 p : path) sb.append(p.x).append(',').append(p.y).append(',').append(p.z).append(';');
        return sb.toString();
    }

    /** 从 from 走到 to：按 axisOrder 依次把每个坐标轴走完（每步 1 格），返回含起终点的完整格序列。 */
    private static List<BlockPos3> walk(BlockPos3 from, BlockPos3 to, int[] axisOrder) {
        int x = from.x, y = from.y, z = from.z;
        List<BlockPos3> out = new ArrayList<>();
        out.add(new BlockPos3(x, y, z));
        for (int axis : axisOrder) {
            if (axis == 0) {
                while (x != to.x) {
                    x += x < to.x ? 1 : -1;
                    out.add(new BlockPos3(x, y, z));
                }
            } else if (axis == 1) {
                while (y != to.y) {
                    y += y < to.y ? 1 : -1;
                    out.add(new BlockPos3(x, y, z));
                }
            } else {
                while (z != to.z) {
                    z += z < to.z ? 1 : -1;
                    out.add(new BlockPos3(x, y, z));
                }
            }
        }
        return out;
    }

    /** 统计路径拐弯数（相邻两步方向变化次数；单格路径为 0）。 */
    public static int turns(List<BlockPos3> path) {
        if (path == null || path.size() < 3) return 0;
        int turns = 0;
        int prev = PowerDirs.directionFromTo(path.get(0), path.get(1));
        for (int i = 1; i + 1 < path.size(); i++) {
            int d = PowerDirs.directionFromTo(path.get(i), path.get(i + 1));
            if (d != prev) turns++;
            prev = d;
        }
        return turns;
    }
}
