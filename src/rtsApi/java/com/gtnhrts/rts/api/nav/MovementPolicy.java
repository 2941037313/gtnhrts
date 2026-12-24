package com.gtnhrts.rts.api.nav;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Bounded movement policy; FLY is usable only when the snapshot allows flight and the set contains FLY. */
public record MovementPolicy(
        Set<MoveKind> allowedMoves,
        int maxNodes,
        long maxMillis,
        int maxRecalculations,
        int stuckTicks,
        double maxDeviation,
        boolean requireLineOfSight) {

    public MovementPolicy {
        allowedMoves = copyMoves(allowedMoves);
        if (maxNodes <= 0) {
            throw new IllegalArgumentException("maxNodes must be > 0");
        }
        if (maxMillis <= 0) {
            throw new IllegalArgumentException("maxMillis must be > 0");
        }
        if (maxRecalculations < 0) {
            throw new IllegalArgumentException("maxRecalculations must be >= 0");
        }
        if (stuckTicks <= 0) {
            throw new IllegalArgumentException("stuckTicks must be > 0");
        }
        if (!Double.isFinite(maxDeviation) || maxDeviation <= 0) {
            throw new IllegalArgumentException("maxDeviation must be finite and > 0");
        }
    }

    private static Set<MoveKind> copyMoves(Set<MoveKind> source) {
        Objects.requireNonNull(source, "allowedMoves");
        LinkedHashSet<MoveKind> copy = new LinkedHashSet<>();
        for (MoveKind move : source) {
            copy.add(Objects.requireNonNull(move, "move"));
        }
        return Collections.unmodifiableSet(copy);
    }

    public static MovementPolicy standard() {
        return new MovementPolicy(EnumSet.allOf(MoveKind.class), 20000, 250L, 3, 40, 1.5, true);
    }
}
