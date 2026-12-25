package com.gtnhrts.rts.autocore.nav;

/** Finite closed local/world collision box; max must strictly exceed min. */
public record NavAabb(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    public NavAabb {
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
                || maxX <= minX || maxY <= minY || maxZ <= minZ) {
            throw new IllegalArgumentException("RTS-NAV-003 invalid AABB");
        }
    }

    public boolean intersects(NavAabb other) {
        if (other == null) return false;
        return minX < other.maxX && maxX > other.minX && minY < other.maxY && maxY > other.minY
                && minZ < other.maxZ && maxZ > other.minZ;
    }

    public NavAabb offset(double x, double y, double z) {
        return new NavAabb(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z);
    }
}
