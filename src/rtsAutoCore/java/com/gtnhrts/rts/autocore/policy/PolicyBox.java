package com.gtnhrts.rts.autocore.policy;

/** Inclusive bounded cuboid; the same bounds are used for regions and legacy mapping. */
public record PolicyBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public static final int WORLD_LIMIT = 30_000_000;

    public PolicyBox {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
        for (int value : new int[] {minX, minY, minZ, maxX, maxY, maxZ}) {
            if (value < -WORLD_LIMIT || value > WORLD_LIMIT) {
                throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
            }
        }
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }
}
