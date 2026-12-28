package com.gtnhrts.navigation;

import com.gtnhrts.world.BlockPos3;
import java.util.List;

/** 两个地面点确定底面，向上数的高度只包括可活动空间。坐标和显示的顶层均包含在内。 */
public record FlightZone(String name, int minX, int floor, int minZ, int maxX, int top, int maxZ, boolean enabled) {
    public static final int DEFAULT_HEIGHT = 5;

    public static FlightZone fromGround(String name, BlockPos3 a, BlockPos3 b, int height) {
        int base = Math.min(a.y, b.y);
        if (base < 0 || base >= 255) throw new IllegalArgumentException("Ground outside build height");
        return new FlightZone(name, Math.min(a.x, b.x), base, Math.min(a.z, b.z),
                Math.max(a.x, b.x), base + Math.max(1, Math.min(255 - base, height)), Math.max(a.z, b.z), true);
    }

    public int height() { return top - floor; }
    public int width() { return maxX - minX + 1; }
    public int depth() { return maxZ - minZ + 1; }

    public FlightZone withEnabled(boolean value) {
        return new FlightZone(name, minX, floor, minZ, maxX, top, maxZ, value);
    }

    public FlightZone renamed(String label) {
        return new FlightZone(label, minX, floor, minZ, maxX, top, maxZ, enabled);
    }

    public boolean sameBox(FlightZone other) {
        return minX == other.minX && minZ == other.minZ && maxX == other.maxX && maxZ == other.maxZ
                && floor == other.floor && top == other.top;
    }

    /** 检查脚和头两格。屋顶的上一格可以通过，玩家来自下方时也不能钻进禁飞区。 */
    public boolean contains(int x, int y, int z) {
        return enabled && y <= top && y + 1 >= floor && x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public static boolean contains(List<FlightZone> zones, int x, int y, int z) {
        for (FlightZone zone : zones) if (zone.contains(x, y, z)) return true;
        return false;
    }
}
