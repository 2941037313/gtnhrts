package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.List;
import java.util.Objects;

/**
 * Real collision and selection boxes for one world cell. {@code loaded=false} (unloaded or unreadable)
 * always has empty boxes and callers must treat it as unknown, never as air.
 */
public record BlockCollision(
        BlockPos pos,
        boolean loaded,
        List<Box> collisionBoxes,
        List<Box> selectionBoxes) {

    public BlockCollision {
        Objects.requireNonNull(pos, "pos");
        collisionBoxes = List.copyOf(Objects.requireNonNull(collisionBoxes, "collisionBoxes"));
        selectionBoxes = List.copyOf(Objects.requireNonNull(selectionBoxes, "selectionBoxes"));
        if (!loaded && (!collisionBoxes.isEmpty() || !selectionBoxes.isEmpty())) {
            throw new IllegalArgumentException("unloaded block collision must not carry boxes");
        }
    }
}
