package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;

/**
 * 建设订单使用的不可变轴对齐选区快照（inclusive min/max，与 {@link PassiveBlacklistStore.Region} 一致）。
 *
 * <p>构造时自动规范化坐标顺序；不持有 WorkArea 引用，保证订单下单后不受后续划区变更影响。</p>
 */
public final class AreaBox {
    public final int minX, minY, minZ;
    public final int maxX, maxY, maxZ;

    public AreaBox(int x1, int y1, int z1, int x2, int y2, int z2) {
        this.minX = Math.min(x1, x2);
        this.minY = Math.min(y1, y2);
        this.minZ = Math.min(z1, z2);
        this.maxX = Math.max(x1, x2);
        this.maxY = Math.max(y1, y2);
        this.maxZ = Math.max(z1, z2);
    }

    public static AreaBox of(BlockPos3 a, BlockPos3 b) {
        if (a == null || b == null) throw new IllegalArgumentException("AreaBox corners must not be null");
        return new AreaBox(a.x, a.y, a.z, b.x, b.y, b.z);
    }

    public static AreaBox of(PassiveBlacklistStore.Region region) {
        if (region == null) return null;
        return new AreaBox(region.minX, region.minY, region.minZ, region.maxX, region.maxY, region.maxZ);
    }

    public boolean contains(BlockPos3 pos) {
        return pos != null && contains(pos.x, pos.y, pos.z);
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    public boolean containsXZ(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public boolean containsY(int y) {
        return y >= minY && y <= maxY;
    }

    public int width() {
        return maxX - minX + 1;
    }

    public int height() {
        return maxY - minY + 1;
    }

    public int depth() {
        return maxZ - minZ + 1;
    }

    public int columnCount() {
        return width() * depth();
    }

    public int centerX() {
        return (minX + maxX) / 2;
    }

    public int centerZ() {
        return (minZ + maxZ) / 2;
    }

    public BlockPos3 center() {
        return new BlockPos3(centerX(), (minY + maxY) / 2, centerZ());
    }

    public String describe() {
        return "[" + minX + "," + minY + "," + minZ + " -> " + maxX + "," + maxY + "," + maxZ + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AreaBox)) return false;
        AreaBox that = (AreaBox) o;
        return minX == that.minX && minY == that.minY && minZ == that.minZ
                && maxX == that.maxX && maxY == that.maxY && maxZ == that.maxZ;
    }

    @Override
    public int hashCode() {
        int h = minX;
        h = 31 * h + minY;
        h = 31 * h + minZ;
        h = 31 * h + maxX;
        h = 31 * h + maxY;
        h = 31 * h + maxZ;
        return h;
    }

    @Override
    public String toString() {
        return "AreaBox" + describe();
    }
}
