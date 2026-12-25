package com.gtnhrts.building.topdown.client.pathfinding;

import com.gtnhrts.navigation.pathing.MobilityMath;

/** 俯视点选的目标是脚底站位。原版碰撞箱的 maxY 已经是世界坐标。 */
record TopDownDestination(int y, boolean land) {
    static double surface(int blockY, double top, double below) {
        if (Double.isFinite(top)) return top;
        return Double.isFinite(below) ? below : blockY;
    }

    static TopDownDestination resolve(int blockY, double surface, int offset, int feetY, boolean airborne,
                                      boolean supported, boolean automatic) {
        int destination = offset > 1 ? blockY + offset : MobilityMath.computeFeetBlockY(surface, true);
        // 已在飞行时，单击保持高度，双击才要求降落。没有支撑的空中目标只能悬停。
        if (airborne && offset == 0) return new TopDownDestination(Math.max(feetY, destination), false);
        boolean land = supported && (offset == 1 || offset == 0 && automatic);
        return new TopDownDestination(destination, land);
    }
}
