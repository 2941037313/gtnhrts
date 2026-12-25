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
        double x = feet.x();
        double y = feet.y();
        double z = feet.z();
        return new NavAabb(x + 0.2d, y, z + 0.2d, x + 0.8d, y + PLAYER_HEIGHT, z + 0.8d);
    }

    /** Checks all block cells overlapped by the player box; absent/unloaded cells fail closed. */
    public static boolean fits(NavWorld world, WorldPos feet) {
        if (world == null || feet == null || feet.dimension() != world.dimension()) return false;
        NavAabb box = playerBox(feet.pos());
        int minX = (int) Math.floor(box.minX());
        int maxX = (int) Math.floor(Math.nextDown(box.maxX()));
        int minY = (int) Math.floor(box.minY());
        int maxY = (int) Math.floor(Math.nextDown(box.maxY()));
        int minZ = (int) Math.floor(box.minZ());
        int maxZ = (int) Math.floor(Math.nextDown(box.maxZ()));
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    Optional<NavBlock> found = world.blockAt(new BlockPos(x, y, z));
                    if (found.isEmpty() || !found.get().loaded()) return false;
                    NavBlock block = found.get();
                    for (NavAabb local : block.collision()) {
                        if (box.intersects(local.offset(x, y, z))) return false;
                    }
                }
            }
        }
        return true;
    }
}
