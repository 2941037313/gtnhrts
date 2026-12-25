package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Immutable compiled world; absent/unloaded blocks are non-traversable, never guessed air. */
public record NavWorld(long worldRevision, int dimension, List<NavBlock> blocks) {
    public NavWorld {
        if (worldRevision < 0L || blocks == null) throw new IllegalArgumentException("RTS-NAV-003");
        List<NavBlock> copy = new ArrayList<>();
        for (NavBlock block : blocks) {
            if (block == null) throw new IllegalArgumentException("RTS-NAV-003");
            copy.add(block);
        }
        blocks = List.copyOf(copy);
    }

    /** Linear immutable lookup keeps the record API exactly frozen and avoids mutable hash indexes. */
    public Optional<NavBlock> blockAt(BlockPos pos) {
        if (pos == null) return Optional.empty();
        for (NavBlock block : blocks) if (block.pos().equals(pos)) return Optional.of(block);
        return Optional.empty();
    }
}
