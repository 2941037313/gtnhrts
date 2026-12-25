package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.List;

/** Immutable compiled block: loaded empty air has zero boxes, unloaded is never air. */
public record NavBlock(BlockPos pos, boolean loaded, List<NavAabb> collision, boolean door,
        boolean openableDoor, boolean ladder, boolean water, boolean lava, boolean blocksSight, String blockId) {
    public NavBlock {
        if (pos == null || collision == null || blockId == null) throw new IllegalArgumentException("RTS-NAV-003");
        List<NavAabb> copy = new ArrayList<>();
        for (NavAabb box : collision) {
            if (box == null) throw new IllegalArgumentException("RTS-NAV-003");
            copy.add(box);
        }
        collision = List.copyOf(copy);
    }

    public boolean passableAir() {
        return loaded && collision.isEmpty();
    }
}
