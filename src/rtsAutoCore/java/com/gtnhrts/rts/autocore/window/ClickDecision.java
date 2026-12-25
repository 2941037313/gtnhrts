package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import java.util.Objects;

/** Click pre-authorization result; replay=true only for RTS-INT-018. */
public record ClickDecision(boolean allowed, boolean replay, String code, String messageKey,
        String opId, WindowIdentity expectedWindow) {
    public ClickDecision {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(expectedWindow, "expectedWindow");
        if (allowed && (replay || code != null || messageKey != null)) throw new IllegalArgumentException("allowed click cannot carry failure");
        if (replay && !"RTS-INT-018".equals(code)) throw new IllegalArgumentException("replay only for 018");
    }
}
