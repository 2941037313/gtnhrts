package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.ViewScope;
import java.util.List;
import java.util.Optional;

/**
 * Main-thread read-only world source returning pure raw records only; it never exposes World,
 * Entity, Block or TileEntity. Implementations must check chunk availability without forcing loads.
 */
public interface WorldReadSource {

    Optional<String> worldIdentity();

    int dimension();

    boolean chunkLoaded(int chunkX, int chunkZ);

    Optional<RawPlayer> readPlayer();

    RawBlock readBlock(int x, int y, int z);

    List<RawTile> readTiles(ViewScope scope);

    List<RawEntity> readEntities(ViewScope scope);

    /**
     * Optional package-internal collision hook used by WorldCollisionQueryImpl. It is only called
     * for cells whose chunk is already loaded and whose readBlock call succeeded. ForgeWorldReadSource
     * supplies real MC AABBs; other sources may override for tests or leave empty.
     */
    default List<Box> collisionBoxes(int x, int y, int z) {
        return List.of();
    }

    /** Optional package-internal selection-box hook paired with {@link #collisionBoxes(int, int, int)}. */
    default List<Box> selectionBoxes(int x, int y, int z) {
        return List.of();
    }
}
