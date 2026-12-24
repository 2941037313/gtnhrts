package com.gtnhrts.rts.api.build;

import java.util.Objects;

/**
 * Protection decision with its source and machine-readable reason. Unknown is treated as deny at
 * enforcement time; the reason text is diagnostic only.
 */
public record ProtectionVerdict(ProtectionDecision decision, ProtectionSource source, String reason) {

    public ProtectionVerdict {
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(reason, "reason");
    }
}
