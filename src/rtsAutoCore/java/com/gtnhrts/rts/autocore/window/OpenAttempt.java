package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import java.util.Objects;

/** Immutable current open attempt; every retry allocates a new openSeq and startedAtTick. */
public record OpenAttempt(long openSeq, InteractionTarget target, OpenPolicy policy,
        String expectedLayoutDigest, long startedAtTick, int attemptNumber) {
    public OpenAttempt {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(expectedLayoutDigest, "expectedLayoutDigest");
        if (openSeq <= 0L || attemptNumber < 1 || expectedLayoutDigest.isEmpty() || startedAtTick < 0L) {
            throw new IllegalArgumentException("invalid open attempt");
        }
    }
}
