package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.BlockView;

/** Pure collision-shape port; only MC-side implementation may inspect real Forge block shapes. */
@FunctionalInterface
public interface NavShapeSource {
    NavBlock shapeOf(BlockView view, long tick);
}
