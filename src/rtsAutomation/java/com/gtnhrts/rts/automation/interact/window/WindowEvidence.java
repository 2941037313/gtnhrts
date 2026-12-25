package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.*;
import java.util.Objects;

/**
 * Metadata-only evidence rows; no inventory tokens, coordinates, cursor contents or arbitrary extra payload.
 * A provisional row is an initial UNKNOWN observation awaiting one bounded terminal convergence; all other
 * rows are final and immutable.
 */
public record WindowEvidence(String sessionId, WindowIdentity window, String opId, ClickKind kind, ClickStatus status, int acceptedCount, long tick, boolean provisional) {
    public WindowEvidence(String sessionId, WindowIdentity window, String opId, ClickKind kind, ClickStatus status, int acceptedCount, long tick) {
        this(sessionId, window, opId, kind, status, acceptedCount, tick, false);
    }
    public WindowEvidence {
        Objects.requireNonNull(sessionId, "sessionId"); Objects.requireNonNull(window, "window");
        if (sessionId.isEmpty() || sessionId.length() > 96) throw new IllegalArgumentException("sessionId");
        if (opId != null && (opId.isEmpty() || opId.length() > 96)) throw new IllegalArgumentException("opId");
        if (acceptedCount < 0 || tick < 0 || (status != null && kind == null)) throw new IllegalArgumentException("evidence");
        if (provisional && (status != ClickStatus.UNKNOWN || acceptedCount != 0)) throw new IllegalArgumentException("only an unsent-verdict UNKNOWN can be provisional");
    }
}
