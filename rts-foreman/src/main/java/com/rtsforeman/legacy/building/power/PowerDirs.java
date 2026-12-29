package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

/**
 * S4 供电规划用的 6 个正交方向，编号与 1.7.10 {@code net.minecraftforge.common.util.ForgeDirection}
 * 的 ordinal 一致（DOWN, UP, NORTH, SOUTH, WEST, EAST），方便探针/执行层直接按 ordinal 映射。
 *
 * <p>面连接位/输出面/输入面都用 {@code 1 << dir} 的 bitmask 表示。纯 Java，无 MC 依赖。</p>
 */
public final class PowerDirs {
    public static final int COUNT = 6;
    /** -Y */
    public static final int DOWN = 0;
    /** +Y */
    public static final int UP = 1;
    /** -Z */
    public static final int NORTH = 2;
    /** +Z */
    public static final int SOUTH = 3;
    /** -X */
    public static final int WEST = 4;
    /** +X */
    public static final int EAST = 5;
    /** 无来向（搜索起点 / 路径首格之前）的哨兵值；不是合法方向。 */
    public static final int NONE = 6;
    /** 6 个方向全部允许（0x3F）。 */
    public static final int ALL = 0x3F;

    public static final int[] DX = {0, 0, 0, 0, -1, 1};
    public static final int[] DY = {-1, 1, 0, 0, 0, 0};
    public static final int[] DZ = {0, 0, -1, 1, 0, 0};
    public static final int[] OPPOSITE = {UP, DOWN, SOUTH, NORTH, EAST, WEST};

    private PowerDirs() {}

    public static boolean valid(int dir) {
        return dir >= 0 && dir < COUNT;
    }

    public static int bit(int dir) {
        return 1 << dir;
    }

    public static boolean allows(int mask, int dir) {
        return valid(dir) && (mask & (1 << dir)) != 0;
    }

    public static BlockPos3 offset(BlockPos3 p, int dir) {
        return new BlockPos3(p.x + DX[dir], p.y + DY[dir], p.z + DZ[dir]);
    }

    public static int offsetX(BlockPos3 p, int dir) {
        return p.x + DX[dir];
    }

    /**
     * 返回从 {@code from} 指向 6-邻格 {@code to} 的方向编号；不相邻（或同一格）返回 -1。
     */
    public static int directionFromTo(BlockPos3 from, BlockPos3 to) {
        if (from == null || to == null) return -1;
        int dx = to.x - from.x;
        int dy = to.y - from.y;
        int dz = to.z - from.z;
        for (int d = 0; d < COUNT; d++) {
            if (DX[d] == dx && DY[d] == dy && DZ[d] == dz) return d;
        }
        return -1;
    }

    public static int countBits(int mask) {
        return Integer.bitCount(mask & ALL);
    }
}
