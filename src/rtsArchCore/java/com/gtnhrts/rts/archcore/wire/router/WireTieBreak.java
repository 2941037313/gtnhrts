package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;

/** Deterministic total-order tie break: f, bends, steps, x,y,z, incoming ordinal. */
public final class WireTieBreak {
    private WireTieBreak() {
    }

    public static int compare(WireSearchState a, WireSearchState b, GridPos target, WireCostModel cost) {
        long fa = a.cost() + WireHeuristic.estimate(a.pos(), target, cost);
        long fb = b.cost() + WireHeuristic.estimate(b.pos(), target, cost);
        int c = Long.compare(fa, fb);
        if (c != 0) return c;
        c = Integer.compare(a.bends(), b.bends());
        if (c != 0) return c;
        c = Integer.compare(a.steps(), b.steps());
        if (c != 0) return c;
        c = Integer.compare(a.pos().x(), b.pos().x());
        if (c != 0) return c;
        c = Integer.compare(a.pos().y(), b.pos().y());
        if (c != 0) return c;
        c = Integer.compare(a.pos().z(), b.pos().z());
        if (c != 0) return c;
        return Integer.compare(a.incoming() == null ? -1 : a.incoming().ordinal(),
                b.incoming() == null ? -1 : b.incoming().ordinal());
    }
}
