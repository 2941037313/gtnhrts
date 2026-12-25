package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Immutable compiled world; absent/unloaded blocks are non-traversable, never guessed air. */
public final class NavWorld {
    private final long worldRevision;
    private final int dimension;
    private final List<NavBlock> blocks;
    private final Map<BlockPos, NavBlock> index;

    public NavWorld(long worldRevision, int dimension, List<NavBlock> blocks) {
        if (worldRevision < 0L || blocks == null) throw new IllegalArgumentException("RTS-NAV-003");
        this.worldRevision = worldRevision;
        this.dimension = dimension;
        List<NavBlock> copy = new ArrayList<>();
        LinkedHashMap<BlockPos, NavBlock> map = new LinkedHashMap<>();
        for (NavBlock block : blocks) {
            if (block == null || map.putIfAbsent(block.pos(), block) != null) {
                throw new IllegalArgumentException("RTS-NAV-003");
            }
            copy.add(block);
        }
        this.blocks = Collections.unmodifiableList(copy);
        this.index = Collections.unmodifiableMap(map);
    }

    public long worldRevision() { return worldRevision; }
    public int dimension() { return dimension; }
    public List<NavBlock> blocks() { return blocks; }

    public Optional<NavBlock> blockAt(BlockPos pos) {
        if (pos == null) return Optional.empty();
        return Optional.ofNullable(index.get(pos));
    }
}
