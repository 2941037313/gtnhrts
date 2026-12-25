package com.gtnhrts.rts.autocore.production.shared;

import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import java.util.Objects;

/**
 * Shared energy is a capacity-only gate. It never serializes machines and never participates
 * in material-port exclusivity or input merging.
 */
public final class SharedEnergyGate {

    public record Decision(boolean allowed, int active, int capacity, int requested, int available, String reasonCode) {
        public Decision {
            if (active < 0 || capacity <= 0 || requested <= 0 || available < 0 || reasonCode == null) {
                throw new IllegalArgumentException("invalid energy decision");
            }
        }
    }

    /** Pure evaluation; callers supply the current active count from the claim ledger. */
    public synchronized Decision evaluate(SharedGroup group, int activeClaims, int requestedParallel) {
        Objects.requireNonNull(group, "group");
        if (group.kind() != SharedKind.ENERGY) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-007", "not an ENERGY group");
        }
        if (activeClaims < 0 || requestedParallel <= 0) {
            throw new IllegalArgumentException("activeClaims must be >= 0 and requestedParallel must be > 0");
        }
        long demand = (long) activeClaims + requestedParallel;
        boolean allowed = demand <= group.capacity();
        int available = Math.max(0, group.capacity() - activeClaims);
        return new Decision(allowed, activeClaims, group.capacity(), requestedParallel, available,
                allowed ? "" : "RTS-EXEC-006");
    }

    public boolean allows(SharedGroup group, int activeClaims) {
        return evaluate(group, activeClaims, 1).allowed();
    }
}
