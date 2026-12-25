package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.world.BlockPos;

/** Pure planned edge; only legal C03 movement kinds are representable. */
public record NavMove(BlockPos from, BlockPos to, MoveKind kind, int ticks, double cost) {
    public NavMove {
        if (from == null || to == null || kind == null) throw new IllegalArgumentException("move");
        if (ticks < 0 || !Double.isFinite(cost) || cost < 0) throw new IllegalArgumentException("move cost");
    }
}
