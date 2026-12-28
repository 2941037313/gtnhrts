package com.gtnhrts.navigation.pathing;

import com.gtnhrts.world.BlockPos3;

/** 沿终点的实际方位取已知地形中的一段。临时末端不改变订单的目标和到达条件。 */
record TravelLine(BlockPos3 end, boolean partial, int distance, int surface) {
    private static final int MAX_SPAN = 512;
    private static final int MIN_SPAN = 12;

    static TravelLine scan(IWorldView world, BlockPos3 from, BlockPos3 target, boolean completeOnly) {
        if (target == null) return null;
        int dx = target.x - from.x, dz = target.z - from.z;
        int length = Math.max(Math.abs(dx), Math.abs(dz));
        int distance = (int) Math.hypot(dx, dz);
        int surface = world.surfaceHeight(from.x, from.z);
        int x = from.x, z = from.z, n = 0;
        for (int i = 1; i <= Math.min(length, MAX_SPAN); i++) {
            int nx = from.x + (int) Math.round((double) dx * i / length);
            int nz = from.z + (int) Math.round((double) dz * i / length);
            if (!world.isLoaded(nx,nz) || x != nx && z != nz && (!world.isLoaded(x,nz) || !world.isLoaded(nx,z))) break;
            if (distance >= 96) surface = Math.max(surface, world.surfaceHeight(nx,nz));
            x = nx;
            z = nz;
            n = i;
        }
        if (n == length) return new TravelLine(target, false, distance, surface);
        if (completeOnly || n < MIN_SPAN) return null;
        // 留出制动和下一区块同步的距离，避免在区块边缘斜切未加载的格子。
        n -= Math.min(12, n / 6);
        var edge = new BlockPos3(from.x + (int) Math.round((double) dx * n / length), from.y,
                from.z + (int) Math.round((double) dz * n / length));
        return new TravelLine(edge, true, distance, surface);
    }

    int cruiseHeight(int minimum, boolean airborne) {
        if (distance < 96) return minimum;
        // 远途通常升至 128，遇山脊再升。续段保持已有高度，避免每次加载新区块又爬一层。
        int clearance = Math.min(24, distance / 10);
        int high = Math.max(Math.min(128, 64 + distance / 6), surface + clearance);
        if (!airborne) high = Math.max(high, minimum + 7);
        return Math.max(minimum, Math.min(253, high));
    }
}
