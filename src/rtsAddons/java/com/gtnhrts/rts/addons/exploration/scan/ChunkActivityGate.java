package com.gtnhrts.rts.addons.exploration.scan;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Answers only whether a chunk is already active in the supplied snapshot. It never consults
 * a live World, requests a ticket, loads or generates a chunk. Activity is inferred from
 * loaded block observations, so a missing chunk is simply inactive.
 */
public final class ChunkActivityGate {

    private final Set<Long> activeChunks;

    public ChunkActivityGate(WorldSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        LinkedHashSet<Long> keys = new LinkedHashSet<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null && block.loaded()) {
                keys.add(chunkKey(block.pos().x() >> 4, block.pos().z() >> 4));
            }
        }
        this.activeChunks = Collections.unmodifiableSet(keys);
    }

    /** True only when a loaded block from that chunk exists in the snapshot. */
    public boolean isLoaded(int chunkX, int chunkZ) {
        return activeChunks.contains(chunkKey(chunkX, chunkZ));
    }

    /** True when the block's chunk is active according to the snapshot. */
    public boolean isLoadedAt(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        return isLoaded(pos.x() >> 4, pos.z() >> 4);
    }

    /** Number of distinct active chunks observed. */
    public int activeChunkCount() {
        return activeChunks.size();
    }

    /** Immutable set of active chunk keys; see {@link #chunkKey(int, int)}. */
    public Set<Long> activeChunks() {
        return activeChunks;
    }

    /** Packs chunk coordinates into one stable long key. */
    public static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xffffffffL);
    }
}
