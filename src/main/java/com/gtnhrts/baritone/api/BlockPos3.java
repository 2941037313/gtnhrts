package com.gtnhrts.baritone.api;

/**
 * Immutable 3D integer block coordinate for MC 1.7.10 (replacing 1.8+ BlockPos) with Baritone's fast long hash.
 */
public final class BlockPos3 {
    public final int x;
    public final int y;
    public final int z;

    public BlockPos3(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public static long longHash(int x, int y, int z) {
        long hash = 3241L;
        hash = 3457689L * hash + x;
        hash = 8734625L * hash + y;
        hash = 2873465L * hash + z;
        return hash;
    }

    public long longHash() {
        return longHash(x, y, z);
    }

    public BlockPos3 offset(int dx, int dy, int dz) {
        return new BlockPos3(x + dx, y + dy, z + dz);
    }

    public BlockPos3 up() {
        return new BlockPos3(x, y + 1, z);
    }

    public BlockPos3 up(int n) {
        return new BlockPos3(x, y + n, z);
    }

    public BlockPos3 down() {
        return new BlockPos3(x, y - 1, z);
    }

    public BlockPos3 down(int n) {
        return new BlockPos3(x, y - n, z);
    }

    public double distSq(double px, double py, double pz) {
        double dx = (x + 0.5) - px;
        double dy = (y + 0.5) - py;
        double dz = (z + 0.5) - pz;
        return dx * dx + dy * dy + dz * dz;
    }

    public double distSq(BlockPos3 other) {
        double dx = x - other.x;
        double dy = y - other.y;
        double dz = z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public double dist(BlockPos3 other) {
        return Math.sqrt(distSq(other));
    }

    public int manhattan(BlockPos3 other) {
        return Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BlockPos3)) return false;
        BlockPos3 that = (BlockPos3) o;
        return x == that.x && y == that.y && z == that.z;
    }

    @Override
    public int hashCode() {
        return (int) longHash(x, y, z);
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }
}
