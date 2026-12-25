package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Optional;

/** Basic player-box collision query; missing/unloaded blocks conservatively deny passage. */
public final class NavCollision {
    public static final double PLAYER_WIDTH = 0.6d;
    public static final double PLAYER_HEIGHT = 1.8d;
    public static final double EYE_HEIGHT = 1.62d;
    private NavCollision() { }

    public static NavAabb playerBox(BlockPos feet) {
        if (feet == null) throw new IllegalArgumentException("feet");
        return playerBox(feet.x(), feet.y(), feet.z());
    }

    public static NavAabb playerBox(double x, double feetY, double z) {
        if (!Double.isFinite(x) || !Double.isFinite(feetY) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("feet coordinates");
        }
        return new NavAabb(x + 0.2d, feetY, z + 0.2d, x + 0.8d, feetY + PLAYER_HEIGHT, z + 0.8d);
    }

    /** Checks all block cells overlapped by the player box; absent/unloaded cells fail closed. */
    public static boolean fits(NavWorld world, WorldPos feet) {
        return fitsAt(world, feet == null ? 0 : feet.pos().x(), feet == null ? 0 : feet.pos().y(),
                feet == null ? 0 : feet.pos().z(), false) && feet != null && feet.dimension() == world.dimension();
    }

    /**
     * Collision at a physical feet height. Openable wooden doors may be crossed only when the caller
     * has a door policy; missing cells, unloaded cells and lava fail closed.
     */
    public static boolean fitsAt(NavWorld world, int x, double feetY, int z, boolean mayOpenDoor) {
        if (world == null || !Double.isFinite(feetY)) return false;
        NavAabb box;
        try {
            box = playerBox(x, feetY, z);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        int minX = (int) Math.floor(box.minX());
        int maxX = (int) Math.floor(Math.nextDown(box.maxX()));
        int minY = (int) Math.floor(box.minY());
        int maxY = (int) Math.floor(Math.nextDown(box.maxY()));
        int minZ = (int) Math.floor(box.minZ());
        int maxZ = (int) Math.floor(Math.nextDown(box.maxZ()));
        for (int bx = minX; bx <= maxX; bx++) {
            for (int by = minY; by <= maxY; by++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    Optional<NavBlock> found = world.blockAt(new BlockPos(bx, by, bz));
                    if (found.isEmpty() || !found.get().loaded()) return false;
                    NavBlock block = found.get();
                    if (block.lava()) return false;
                    if (block.openableDoor() && mayOpenDoor) continue;
                    for (NavAabb local : block.collision()) {
                        if (box.intersects(local.offset(bx, by, bz))) return false;
                    }
                }
            }
        }
        return true;
    }
}
